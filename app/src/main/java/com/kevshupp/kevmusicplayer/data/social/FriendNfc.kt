package com.kevshupp.kevmusicplayer.data.social

import android.app.Activity
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.HostApduService
import android.nfc.tech.IsoDep
import android.os.Bundle

/**
 * Agregar un amigo juntando los teléfonos. Android Beam ya no existe: el teléfono con Amigos abierto emula una
 * tarjeta ([FriendNfcService]) y el otro la lee. El código solo se entrega mientras [sharedCode] no es null.
 */
object FriendNfc {
    @Volatile
    var sharedCode: String? = null

    // Debe coincidir con res/xml/friend_apdu_service.xml ("KEVMUSIC" en el rango propietario F0)
    private val AID = byteArrayOf(0xF0.toByte()) + "KEVMUSIC".toByteArray()
    internal val SELECT = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, AID.size.toByte()) + AID + byteArrayOf(0x00)
    internal val OK = byteArrayOf(0x90.toByte(), 0x00)

    fun isAvailable(activity: Activity) = NfcAdapter.getDefaultAdapter(activity) != null

    fun isEnabled(activity: Activity) = NfcAdapter.getDefaultAdapter(activity)?.isEnabled == true

    /** [onCode] llega en un hilo de NFC, no en el principal. */
    fun startReading(activity: Activity, onCode: (String) -> Unit) {
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
        NfcAdapter.getDefaultAdapter(activity)?.enableReaderMode(activity, { tag -> read(tag)?.let(onCode) }, flags, null)
    }

    fun stopReading(activity: Activity) {
        NfcAdapter.getDefaultAdapter(activity)?.disableReaderMode(activity)
    }

    private fun read(tag: Tag): String? {
        val iso = IsoDep.get(tag) ?: return null
        return runCatching {
            iso.use {
                it.connect()
                val answer = it.transceive(SELECT)
                if (answer.size <= OK.size || !answer.takeLast(OK.size).toByteArray().contentEquals(OK)) null
                else Friends.parseCode(String(answer, 0, answer.size - OK.size))
            }
        }.getOrNull()
    }
}

class FriendNfcService : HostApduService() {
    override fun processCommandApdu(commandApdu: ByteArray, extras: Bundle?): ByteArray {
        val code = FriendNfc.sharedCode
        // "Archivo no encontrado" si no se está compartiendo
        return if (code != null && commandApdu.contentEquals(FriendNfc.SELECT)) code.toByteArray() + FriendNfc.OK
        else byteArrayOf(0x6A, 0x82.toByte())
    }

    override fun onDeactivated(reason: Int) {}
}
