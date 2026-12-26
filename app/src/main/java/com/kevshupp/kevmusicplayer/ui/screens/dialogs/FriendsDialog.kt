package com.kevshupp.kevmusicplayer.ui.screens.dialogs

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.kevshupp.kevmusicplayer.data.cloud.CloudUser
import com.kevshupp.kevmusicplayer.data.social.FriendNfc
import com.kevshupp.kevmusicplayer.data.social.FriendProfile
import com.kevshupp.kevmusicplayer.data.social.Friends
import com.kevshupp.kevmusicplayer.data.social.Friendship
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

private fun Context.activity(): Activity? = generateSequence(this) { (it as? ContextWrapper)?.baseContext }
    .filterIsInstance<Activity>().firstOrNull()

private fun qrBitmap(text: String): Bitmap {
    val size = 256
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
    val pixels = IntArray(size * size) { if (matrix[it % size, it / size]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

/** [initialCode]: código que llegó por un enlace; se busca al abrir y se pide confirmación. */
@Composable
fun FriendsDialog(user: CloudUser?, initialCode: String? = null, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.activity() }
    val isEs = remember { context.resources.configuration.locales[0].language == "es" }
    fun t(es: String, en: String) = if (isEs) es else en
    val scope = rememberCoroutineScope()

    var friendships by remember { mutableStateOf<List<Friendship>>(emptyList()) }
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var candidate by remember { mutableStateOf<FriendProfile?>(null) }
    var toRemove by remember { mutableStateOf<FriendProfile?>(null) }
    var reading by remember { mutableStateOf(false) }

    val uid = user?.uid
    val myCode = remember(uid) { uid?.let { Friends.codeFor(it) } }

    fun failure(e: Exception) {
        if (e is CancellationException) throw e
        message = t("No se pudo: ", "Failed: ") + (e.localizedMessage ?: e.javaClass.simpleName)
    }

    fun run(block: suspend () -> Unit) {
        scope.launch { try { block() } catch (e: Exception) { failure(e) } }
    }

    fun search(raw: String) {
        val code = Friends.parseCode(raw)
        message = when {
            code == null -> t("Ese código no es válido", "That code is not valid")
            code == myCode -> t("Ese es tu propio código", "That is your own code")
            else -> null
        }
        if (code == null || code == myCode) return
        run {
            val found = Friends.lookup(code)
            if (found == null) message = t("Nadie tiene ese código", "Nobody has that code") else candidate = found
        }
    }

    if (user != null) {
        LaunchedEffect(user.uid) {
            try { Friends.publishCode(user) } catch (e: Exception) { failure(e) }
        }
        LaunchedEffect(user.uid) {
            Friends.observe(user.uid)
                .catch { message = t("No se pudo leer tus amigos: ", "Couldn't load friends: ") + it.localizedMessage }
                .collect { friendships = it }
        }
        LaunchedEffect(user.uid, initialCode) { initialCode?.let { search(it) } }
    }

    // Con esta pantalla abierta, el otro teléfono puede leer el código acercándose
    DisposableEffect(myCode) {
        FriendNfc.sharedCode = myCode
        onDispose {
            FriendNfc.sharedCode = null
            activity?.let { FriendNfc.stopReading(it) }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor()),
            modifier = Modifier.fillMaxWidth(0.92f).padding(vertical = 24.dp)
        ) {
            Column(
                modifier = Modifier.padding(22.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("Amigos", "Friends"), fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, t("Cerrar", "Close")) }
                }

                if (user == null || myCode == null) {
                    Text(t("Inicia sesión con Google desde tu perfil para agregar amigos.", "Sign in with Google from your profile to add friends."),
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                    return@Column
                }

                val qr = remember(myCode) { qrBitmap(Friends.link(myCode)).asImageBitmap() }
                Image(
                    bitmap = qr,
                    contentDescription = t("Tu código QR", "Your QR code"),
                    filterQuality = FilterQuality.None,
                    modifier = Modifier.size(170.dp).clip(RoundedCornerShape(12.dp))
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Friends.format(myCode), fontSize = 22.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
                    IconButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(
                            Intent.EXTRA_TEXT,
                            t("Agrégame en KevMusic con el código ", "Add me on KevMusic with the code ") + Friends.format(myCode)
                        )
                        context.startActivity(Intent.createChooser(send, null))
                    }) { Icon(Icons.Rounded.Share, t("Compartir código", "Share code"), tint = MaterialTheme.colorScheme.primary) }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
                            GmsBarcodeScanning.getClient(context, options).startScan()
                                .addOnSuccessListener { search(it.rawValue.orEmpty()) }
                                .addOnFailureListener {
                                    Toast.makeText(context, t("No se pudo abrir el escáner: ", "Couldn't open the scanner: ") + it.localizedMessage, Toast.LENGTH_LONG).show()
                                }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Escanear QR", "Scan QR"), fontSize = 12.sp)
                    }
                    if (activity != null && remember { FriendNfc.isAvailable(activity) }) {
                        OutlinedButton(
                            onClick = {
                                if (reading) {
                                    FriendNfc.stopReading(activity)
                                    reading = false
                                } else if (!FriendNfc.isEnabled(activity)) {
                                    message = t("Activa NFC en los ajustes del teléfono", "Turn on NFC in your phone settings")
                                } else {
                                    reading = true
                                    message = null
                                    FriendNfc.startReading(activity) { code ->
                                        activity.runOnUiThread {
                                            FriendNfc.stopReading(activity)
                                            reading = false
                                            search(code)
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Nfc, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (reading) t("Cancelar", "Cancel") else t("Leer por NFC", "Read with NFC"), fontSize = 12.sp)
                        }
                    }
                }
                if (reading) {
                    Text(t("Junta la parte trasera de los dos teléfonos. El otro solo tiene que tener Amigos abierto.",
                        "Hold the two phones back to back. The other one just needs Friends open."),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                }

                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(12) },
                    label = { Text(t("Código de tu amigo", "Your friend's code")) },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = { search(input) }, enabled = input.isNotBlank()) {
                            Icon(Icons.Rounded.PersonAdd, t("Agregar", "Add"))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                message?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }

                fun remove(friend: FriendProfile) = run { Friends.remove(user.uid, friend.uid) }

                val requests = friendships.filter { !it.accepted && it.incoming }
                val friends = friendships.filter { it.accepted }
                val sent = friendships.filter { !it.accepted && !it.incoming }

                if (requests.isNotEmpty()) SectionTitle(t("Solicitudes", "Requests"))
                requests.forEach { f ->
                    FriendRow(f.friend) {
                        IconButton(onClick = { run { Friends.accept(user, f.friend.uid) } }) {
                            Icon(Icons.Rounded.Check, t("Aceptar", "Accept"), tint = MaterialTheme.colorScheme.primary)
                        }
                        IconButton(onClick = { remove(f.friend) }) { Icon(Icons.Rounded.Close, t("Rechazar", "Decline")) }
                    }
                }
                SectionTitle(t("Tus amigos", "Your friends"))
                if (friends.isEmpty()) {
                    Text(t("Todavía no tienes ninguno", "None yet"), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
                friends.forEach { f ->
                    FriendRow(f.friend) {
                        IconButton(onClick = { toRemove = f.friend }) { Icon(Icons.Rounded.PersonRemove, t("Eliminar", "Remove")) }
                    }
                }
                sent.forEach { f ->
                    FriendRow(f.friend, t("Solicitud enviada", "Request sent")) {
                        IconButton(onClick = { remove(f.friend) }) { Icon(Icons.Rounded.Close, t("Cancelar", "Cancel")) }
                    }
                }
            }
        }
    }

    val me = user ?: return
    candidate?.let { friend ->
        val current = friendships.firstOrNull { it.friend.uid == friend.uid }
        AlertDialog(
            onDismissRequest = { candidate = null },
            title = { Text(friend.name) },
            text = {
                Text(
                    when {
                        current?.accepted == true -> t("Ya sois amigos.", "You're already friends.")
                        current?.incoming == true -> t("Te envió una solicitud. ¿Aceptarla?", "Sent you a request. Accept it?")
                        current != null -> t("Ya le enviaste una solicitud.", "You already sent a request.")
                        else -> t("¿Enviar solicitud de amistad?", "Send a friend request?")
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    candidate = null
                    input = ""
                    run {
                        if (current == null) Friends.request(me, friend)
                        else if (!current.accepted && current.incoming) Friends.accept(me, friend.uid)
                    }
                }) { Text(t("Aceptar", "OK")) }
            },
            dismissButton = { TextButton(onClick = { candidate = null }) { Text(t("Cancelar", "Cancel")) } }
        )
    }
    toRemove?.let { friend ->
        AlertDialog(
            onDismissRequest = { toRemove = null },
            title = { Text(t("¿Eliminar a ${friend.name}?", "Remove ${friend.name}?")) },
            confirmButton = {
                TextButton(onClick = {
                    toRemove = null
                    run { Friends.remove(me.uid, friend.uid) }
                }) { Text(t("Eliminar", "Remove")) }
            },
            dismissButton = { TextButton(onClick = { toRemove = null }) { Text(t("Cancelar", "Cancel")) } }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun FriendRow(friend: FriendProfile, note: String? = null, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center
        ) {
            Text(friend.name.take(1).uppercase(), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            if (friend.photo.isNotBlank()) {
                AsyncImage(model = friend.photo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(friend.name, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            note?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)) }
        }
        actions()
    }
}
