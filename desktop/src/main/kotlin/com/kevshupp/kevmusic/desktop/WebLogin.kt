package com.kevshupp.kevmusic.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom

/**
 * "Iniciar sesión con Google" sin el teléfono: un servidor que solo escucha en este equipo sirve una página que
 * usa el SDK web de Firebase (`localhost` es dominio autorizado del proyecto) y devuelve la sesión al PC.
 * El servidor se cierra al terminar o a los 5 minutos, y solo acepta la respuesta con el código de un solo uso.
 */
object WebLogin {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: HttpServer? = null
    private var timeout: Job? = null

    private val _waiting = MutableStateFlow(false)
    val waiting: StateFlow<Boolean> = _waiting
    /** Dirección de la página, por si el navegador no se abre solo. */
    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url

    @Synchronized
    fun start() {
        _url.value?.let { open(it); return }
        val nonce = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val s = runCatching { HttpServer.create(InetSocketAddress(InetAddress.getByName("localhost"), 0), 0) }
            .getOrElse { CloudSession.fail("No se pudo iniciar sesión: ${it.message}"); return }
        val origin = "http://localhost:${s.address.port}"
        s.createContext("/") { ex ->
            runCatching {
                val good = ex.requestURI.query == "s=$nonce"
                when {
                    good && ex.requestMethod == "GET" && ex.requestURI.path == "/" -> reply(ex, 200, "text/html", page(nonce))
                    good && ex.requestMethod == "POST" && ex.requestURI.path == "/done" &&
                        ex.requestHeaders.getFirst("Origin") == origin -> {
                        val j = JSONObject(ex.requestBody.readNBytes(64 * 1024).decodeToString())
                        CloudSession.adopt(
                            j.getString("refreshToken"), j.getString("uid"), j.optString("email"),
                            j.optString("name"), j.optString("photo")
                        )
                        reply(ex, 200, "text/plain", "ok")
                        scope.launch { delay(500); stop() }
                    }
                    else -> reply(ex, 404, "text/plain", "")
                }
            }
            ex.close()
        }
        s.start()
        server = s
        _waiting.value = true
        _url.value = "$origin/?s=$nonce"
        timeout = scope.launch { delay(5 * 60_000); stop() }
        open(_url.value!!)
    }

    @Synchronized
    fun stop() {
        timeout?.cancel()
        server?.stop(0)
        server = null
        _url.value = null
        _waiting.value = false
    }

    private fun open(url: String) {
        scope.launch {
            runCatching {
                if (Platform.isWindows) java.awt.Desktop.getDesktop().browse(java.net.URI(url))
                else ProcessBuilder("xdg-open", url).start()
            }
        }
    }

    private fun reply(ex: com.sun.net.httpserver.HttpExchange, code: Int, type: String, body: String) {
        val bytes = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "$type; charset=utf-8")
        ex.responseHeaders.add("Cache-Control", "no-store")
        ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
    }

    private fun page(nonce: String) = """<!DOCTYPE html>
<html lang="es"><head><meta charset="utf-8"><title>KevMusic Desktop</title>
<style>body{font-family:system-ui,sans-serif;background:#121016;color:#eee;display:grid;place-items:center;height:100vh;margin:0;text-align:center}
button{font-size:16px;padding:12px 22px;border:0;border-radius:14px;background:#ff2d78;color:#fff;cursor:pointer}p{max-width:32em;padding:0 16px}</style></head>
<body><div><h2>KevMusic Desktop</h2><p id="m">Entra con la misma cuenta de Google que usas en el teléfono.</p>
<button id="b">Iniciar sesión con Google</button></div>
<script type="module">
import {initializeApp} from "https://www.gstatic.com/firebasejs/10.14.1/firebase-app.js";
import {getAuth, GoogleAuthProvider, signInWithPopup, signOut} from "https://www.gstatic.com/firebasejs/10.14.1/firebase-auth.js";
const auth = getAuth(initializeApp(${CloudSession.webConfig()}));
const m = document.getElementById("m"), b = document.getElementById("b");
b.onclick = async () => {
  try {
    const p = new GoogleAuthProvider(); p.setCustomParameters({prompt: "select_account"});
    const u = (await signInWithPopup(auth, p)).user;
    const r = await fetch("/done?s=$nonce", {method: "POST", body: JSON.stringify(
      {refreshToken: u.refreshToken, uid: u.uid, email: u.email, name: u.displayName, photo: u.photoURL})});
    if (!r.ok) throw new Error("el PC no aceptó la sesión");
    await signOut(auth);
    b.remove(); m.textContent = "Listo. Ya puedes cerrar esta pestaña y volver a KevMusic.";
  } catch (e) { m.textContent = "No se pudo iniciar sesión: " + e.message; }
};
</script></body></html>"""
}
