package com.kevshupp.kevmusicplayer.data.social

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.kevshupp.kevmusicplayer.data.cloud.CloudUser
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest

data class FriendProfile(val uid: String, val name: String, val photo: String)

/** [incoming]: la pidió la otra persona. Una solicitud sin aceptar no da acceso a nada. */
data class Friendship(val friend: FriendProfile, val accepted: Boolean, val incoming: Boolean)

/**
 * Amigos: `friendCodes/<código>` (nombre y foto, solo se lee sabiendo el código) y un documento por pareja en
 * `friendships/<uidMenor_uidMayor>`. Las reglas están en `app/docs/firestore-amigos.rules`.
 */
object Friends {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val CODE_LENGTH = 8
    private const val LINK = "kevmusic://friend/"

    /** Código recibido por un enlace (la cámara del teléfono leyendo el QR): la app abre Amigos con él. */
    val pendingCode = MutableStateFlow<String?>(null)

    /** Sale del uid: no hay que guardarlo y es el mismo en todos los dispositivos. */
    fun codeFor(uid: String): String =
        MessageDigest.getInstance("SHA-256").digest("friend:$uid".toByteArray())
            .take(CODE_LENGTH).map { ALPHABET[(it.toInt() and 0xFF) % ALPHABET.length] }.joinToString("")

    fun link(code: String) = LINK + code

    /** Acepta el código escrito (con guion, espacios o minúsculas) o el enlace del QR. */
    fun parseCode(raw: String): String? {
        val text = raw.trim()
        val body = if (text.startsWith(LINK, ignoreCase = true)) text.substring(LINK.length) else text
        val code = body.uppercase().filterNot { it == '-' || it.isWhitespace() }
        return code.takeIf { it.length == CODE_LENGTH && it.all { c -> c in ALPHABET } }
    }

    fun format(code: String) = code.chunked(4).joinToString("-")

    internal fun pairId(a: String, b: String) = if (a < b) "${a}_$b" else "${b}_$a"

    private val db get() = FirebaseFirestore.getInstance()

    private fun profileOf(user: CloudUser) = FriendProfile(
        user.uid,
        user.displayName ?: user.email.substringBefore('@'),
        // Una foto elegida en el teléfono es una ruta local: el amigo no la puede ver
        user.photoUrl?.takeIf { it.startsWith("http") }.orEmpty()
    )

    suspend fun publishCode(user: CloudUser) {
        val me = profileOf(user)
        db.collection("friendCodes").document(codeFor(user.uid))
            .set(mapOf("uid" to me.uid, "name" to me.name, "photo" to me.photo)).await()
    }

    suspend fun lookup(code: String): FriendProfile? {
        val doc = db.collection("friendCodes").document(code).get().await()
        val uid = doc.getString("uid") ?: return null
        return FriendProfile(uid, doc.getString("name").orEmpty(), doc.getString("photo").orEmpty())
    }

    suspend fun request(user: CloudUser, friend: FriendProfile) {
        val me = profileOf(user)
        db.collection("friendships").document(pairId(me.uid, friend.uid)).set(
            mapOf(
                "users" to listOf(me.uid, friend.uid).sorted(),
                "from" to me.uid,
                "status" to "pending",
                "names" to mapOf(me.uid to me.name, friend.uid to friend.name),
                "photos" to mapOf(me.uid to me.photo, friend.uid to friend.photo),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
    }

    suspend fun accept(user: CloudUser, friendUid: String) {
        val me = profileOf(user)
        db.collection("friendships").document(pairId(me.uid, friendUid)).update(
            mapOf(
                "status" to "accepted",
                "names.${me.uid}" to me.name,
                "photos.${me.uid}" to me.photo,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
    }

    /** Rechazar una solicitud, cancelar la propia o eliminar a un amigo. */
    suspend fun remove(uid: String, friendUid: String) {
        db.collection("friendships").document(pairId(uid, friendUid)).delete().await()
    }

    suspend fun publishTaste(uid: String, songs: List<TasteSong>) {
        val list = songs.map {
            mapOf("a" to it.artist, "t" to it.title, "al" to it.album, "d" to it.durationMs, "p" to it.plays, "l" to it.liked)
        }
        db.collection("tastes").document(uid).set(mapOf("songs" to list, "updatedAt" to FieldValue.serverTimestamp())).await()
    }

    /** Vacío si el amigo todavía no publicó nada. */
    suspend fun fetchTaste(uid: String): List<TasteSong> {
        val songs = db.collection("tastes").document(uid).get().await().get("songs") as? List<*> ?: return emptyList()
        return songs.filterIsInstance<Map<*, *>>().mapNotNull { m ->
            val title = m["t"] as? String ?: return@mapNotNull null
            TasteSong(
                artist = m["a"] as? String ?: "",
                title = title,
                album = m["al"] as? String ?: "",
                durationMs = (m["d"] as? Number)?.toLong() ?: 0,
                plays = (m["p"] as? Number)?.toInt() ?: 0,
                liked = m["l"] == true
            )
        }
    }

    fun observe(uid: String): Flow<List<Friendship>> = callbackFlow {
        val registration = db.collection("friendships").whereArrayContains("users", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val list = snapshot?.documents.orEmpty().mapNotNull { doc ->
                    val other = (doc.get("users") as? List<*>)?.filterIsInstance<String>()?.firstOrNull { it != uid }
                        ?: return@mapNotNull null
                    Friendship(
                        friend = FriendProfile(
                            other,
                            doc.getString("names.$other").orEmpty(),
                            doc.getString("photos.$other").orEmpty()
                        ),
                        accepted = doc.getString("status") == "accepted",
                        incoming = doc.getString("from") != uid
                    )
                }
                trySend(list.sortedBy { it.friend.name.lowercase() })
            }
        awaitClose { registration.remove() }
    }
}
