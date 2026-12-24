package com.kevshupp.kevmusic.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Teléfono visto por la nube; [data] es su nodo (`state`, `queue`, `queueFrom`…). */
data class CloudPeer(val id: String, val name: String, val data: JSONObject)

/**
 * Lado PC del control entre dispositivos (ver `data/cloud/CloudDevices.kt` en la app): Firebase Realtime Database
 * por su API REST. Los cambios llegan por un flujo de eventos (`text/event-stream`) sobre `users/<uid>`.
 */
object CloudRemote {
    private const val DATABASE_URL = "https://kevmusicplayer-default-rtdb.firebaseio.com"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    // El flujo manda "keep-alive" cada 30 s: sin nada en 75 s está caído
    private val streaming = http.newBuilder().readTimeout(75, TimeUnit.SECONDS).build()
    private val json = "application/json".toMediaType()

    val deviceId: String by lazy {
        val f = File(Config.dir, "device_id")
        runCatching { f.readText().trim() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: ("pc-" + UUID.randomUUID().toString().take(12)).also { Config.dir.mkdirs(); f.writeText(it) }
    }

    private var tree = JSONObject()
    private val _phone = MutableStateFlow<CloudPeer?>(null)
    /** El teléfono en línea: el que está sonando y, si ninguno, el visto más recientemente. */
    val phone: StateFlow<CloudPeer?> = _phone
    private val _commands = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
    val commands: SharedFlow<JSONObject> = _commands
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    /** El último que mandó una orden: es a quien se responde. */
    @Volatile private var replyTo: String? = null

    private class Write(val method: String, val path: String, val body: JSONObject?)
    private val writes = Channel<Write>(Channel.UNLIMITED)

    @Volatile private var closing = false

    /** Al cerrarse la app se borra de la nube, o el teléfono la seguiría viendo sonar. */
    private fun sayGoodbye() {
        closing = true
        runCatching {
            runBlocking {
                withTimeoutOrNull(4000) {
                    val url = url("/devices/$deviceId") ?: return@withTimeoutOrNull
                    val quick = http.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
                    quick.newCall(Request.Builder().url(url).delete().build()).execute()
                        .use { System.err.println("Control por la nube: aviso de cierre, HTTP ${it.code}") }
                }
            }
        }
    }

    init {
        Runtime.getRuntime().addShutdownHook(Thread(::sayGoodbye))
        scope.launch { listen() }
        // Las escrituras salen en orden (pausa antes que posición)
        scope.launch {
            for (w in writes) runCatching {
                val url = url(w.path) ?: return@runCatching
                val body = w.body?.toString()?.toRequestBody(json)
                http.newCall(Request.Builder().url(url).method(w.method, body).build()).execute().use { r ->
                    if (!r.isSuccessful) _error.value = "Base en tiempo real: HTTP ${r.code}"
                }
            }
        }
        // Un teléfono que deja de avisar se da por desconectado
        scope.launch { while (true) { delay(15_000); refresh() } }
    }

    private suspend fun url(path: String): String? {
        val uid = CloudSession.uid ?: return null
        val token = CloudSession.token() ?: return null
        return "$DATABASE_URL/users/$uid$path.json?auth=$token"
    }

    fun publish(node: JSONObject) { if (!closing) writes.trySend(Write("PUT", "/devices/$deviceId", node)) }
    fun remove() { writes.trySend(Write("DELETE", "/devices/$deviceId", null)) }

    /** false si no hay teléfono en línea. */
    fun send(msg: JSONObject): Boolean {
        val target = replyTo?.takeIf { device(it)?.let(::online) == true } ?: _phone.value?.id ?: return false
        val body = JSONObject(msg.toString()).put("at", JSONObject().put(".sv", "timestamp")).put("from", deviceId)
        writes.trySend(Write("POST", "/commands/$target", body))
        return true
    }

    private suspend fun listen() {
        while (true) {
            val url = runCatching { url("") }.getOrNull()
            if (url == null) { clear(); delay(3000); continue }
            val uid = CloudSession.uid
            runCatching {
                val request = Request.Builder().url(url).header("Accept", "text/event-stream").build()
                streaming.newCall(request).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException(
                        if (r.code == 404) "Activa Realtime Database en la consola de Firebase" else "HTTP ${r.code}"
                    )
                    _error.value = null
                    val source = r.body!!.source()
                    var event = ""
                    while (CloudSession.uid == uid) {
                        val line = source.readUtf8Line() ?: break
                        if (line.startsWith("event:")) event = line.substringAfter(':').trim()
                        if (!line.startsWith("data:")) continue
                        // El token caduca cada hora: se vuelve a conectar con uno nuevo
                        if (event == "auth_revoked" || event == "cancel") break
                        if (event != "put" && event != "patch") continue
                        val data = JSONObject(line.substringAfter(':').trim())
                        apply(event, data.getString("path"), data.opt("data"))
                    }
                }
            }.onFailure { _error.value = "Control por la nube: ${it.message}" }
            delay(if (_error.value == null) 500 else 10_000)
        }
    }

    @Synchronized
    private fun clear() { tree = JSONObject(); _phone.value = null }

    @Synchronized
    private fun apply(event: String, path: String, data: Any?) {
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (event == "patch" && data is JSONObject) data.keys().forEach { k -> set(parts + k.split('/'), data.opt(k)) }
        else set(parts, data)
        val mine = tree.optJSONObject("commands")?.optJSONObject(deviceId)
        mine?.keys()?.asSequence()?.sorted()?.toList()?.forEach { key ->
            val cmd = mine.optJSONObject(key) ?: return@forEach
            mine.remove(key)
            writes.trySend(Write("DELETE", "/commands/$deviceId/$key", null))
            // Una orden vieja (la app estaba cerrada) no se ejecuta después
            if (System.currentTimeMillis() - cmd.optLong("at") < 30_000) {
                replyTo = cmd.optString("from").ifBlank { null }
                _commands.tryEmit(cmd)
            }
        }
        refresh()
    }

    private fun set(parts: List<String>, value: Any?) {
        if (parts.isEmpty()) { tree = value as? JSONObject ?: JSONObject(); return }
        var node = tree
        parts.dropLast(1).forEach { p -> node = node.optJSONObject(p) ?: JSONObject().also { node.put(p, it) } }
        if (value == null || value == JSONObject.NULL) node.remove(parts.last()) else node.put(parts.last(), value)
    }

    private fun device(id: String) = tree.optJSONObject("devices")?.optJSONObject(id)
    private fun online(node: JSONObject) = System.currentTimeMillis() - node.optLong("seen") < 90_000

    @Synchronized
    private fun refresh() {
        val devices = tree.optJSONObject("devices")
        val best = devices?.keys()?.asSequence()?.mapNotNull { id -> devices.optJSONObject(id)?.let { id to it } }
            ?.filter { it.second.optString("kind") == "phone" && online(it.second) }
            ?.maxByOrNull { (_, n) -> (if (n.optJSONObject("state")?.optBoolean("playing") == true) 1L shl 50 else 0L) + n.optLong("seen") }
        // Copia: el árbol cambia en su sitio y el flujo no vería la diferencia
        _phone.value = best?.let { (id, n) -> CloudPeer(id, n.optString("name"), JSONObject(n.toString())) }
    }
}
