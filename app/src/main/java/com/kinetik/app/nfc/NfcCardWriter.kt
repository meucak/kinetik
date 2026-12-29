package com.kinetik.app.nfc

import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable

object NfcCardWriter {
    const val NFC_SCHEME = "kinetik"
    const val NFC_HOST = "nfc"
    const val NFC_TOGGLE_PATH = "/toggle"
    const val NFC_TOGGLE_URI = "kinetik://nfc/toggle"
    const val NFC_DEBOUNCE_MS = 3_500L

    sealed class WriteResult {
        data object Success : WriteResult()
        data object ReadOnly : WriteResult()
        data class TooSmall(val maxBytes: Int, val neededBytes: Int) : WriteResult()
        data object Unsupported : WriteResult()
        data class Failed(val message: String) : WriteResult()
    }

    fun isValidToggleIntent(intent: Intent?): Boolean {
        if (intent == null || intent.action != NfcAdapter.ACTION_NDEF_DISCOVERED) return false
        val uri = intent.data ?: return false
        return uri.scheme == NFC_SCHEME &&
            uri.host == NFC_HOST &&
            (uri.path?.startsWith(NFC_TOGGLE_PATH) == true)
    }

    fun buildToggleMessage(packageName: String): NdefMessage {
        val uriRecord = NdefRecord.createUri(NFC_TOGGLE_URI)
        val aarRecord = NdefRecord.createApplicationRecord(packageName)
        return NdefMessage(arrayOf(uriRecord, aarRecord))
    }

    fun writeToggleTag(tag: Tag, packageName: String): WriteResult {
        val message = buildToggleMessage(packageName)
        val neededBytes = message.toByteArray().size

        val ndef = Ndef.get(tag)
        if (ndef != null) {
            return try {
                ndef.connect()
                if (!ndef.isWritable) {
                    WriteResult.ReadOnly
                } else if (ndef.maxSize < neededBytes) {
                    WriteResult.TooSmall(maxBytes = ndef.maxSize, neededBytes = neededBytes)
                } else {
                    ndef.writeNdefMessage(message)
                    WriteResult.Success
                }
            } catch (e: Exception) {
                WriteResult.Failed(e.message ?: "NDEF write error")
            } finally {
                runCatching { ndef.close() }
            }
        }

        val formatable = NdefFormatable.get(tag)
        if (formatable != null) {
            return try {
                formatable.connect()
                formatable.format(message)
                WriteResult.Success
            } catch (e: Exception) {
                WriteResult.Failed(e.message ?: "NDEF format error")
            } finally {
                runCatching { formatable.close() }
            }
        }

        return WriteResult.Unsupported
    }
}
