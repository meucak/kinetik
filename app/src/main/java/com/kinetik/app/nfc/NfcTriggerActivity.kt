package com.kinetik.app.nfc

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.kinetik.app.R
import com.kinetik.app.data.AppPrefs
import com.kinetik.app.data.RecordStatus
import com.kinetik.app.tracking.TrackingBus
import com.kinetik.app.tracking.TrackingService
import com.kinetik.app.ui.LocaleHelper
import com.kinetik.app.ui.MainActivity

class NfcTriggerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleNfcIntent(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNfcIntent(intent)
        finish()
    }

    private fun handleNfcIntent(incoming: Intent?) {
        if (!NfcCardWriter.isValidToggleIntent(incoming)) return

        val prefs = AppPrefs(this)
        val locCtx = LocaleHelper.wrapContext(this, prefs.languageTag)

        if (!prefs.nfcModeEnabled) {
            Toast.makeText(
                applicationContext,
                locCtx.getString(R.string.nfc_mode_disabled_toast),
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val now = System.currentTimeMillis()
        val elapsedSinceLast = now - prefs.lastNfcTriggerMs
        if (elapsedSinceLast in 0L until NfcCardWriter.NFC_DEBOUNCE_MS) {
            return
        }
        prefs.lastNfcTriggerMs = now

        val isRecordingOrPaused =
            TrackingService.isServiceRunning || TrackingBus.state.status != RecordStatus.IDLE

        if (isRecordingOrPaused) {
            TrackingService.sendAction(this, TrackingService.ACTION_STOP, fromNfc = true)
            val msgRes = if (prefs.nfcAutoSaveEnabled) {
                R.string.nfc_stopped_saved_toast
            } else {
                R.string.nfc_stopped_toast
            }
            Toast.makeText(applicationContext, locCtx.getString(msgRes), Toast.LENGTH_SHORT).show()
            return
        }

        val hasFine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            Toast.makeText(
                applicationContext,
                locCtx.getString(R.string.nfc_need_location_perm),
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
            return
        }

        try {
            TrackingService.sendAction(this, TrackingService.ACTION_START, fromNfc = true)
            Toast.makeText(
                applicationContext,
                locCtx.getString(R.string.nfc_started_toast),
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: Exception) {
            Toast.makeText(
                applicationContext,
                locCtx.getString(R.string.nfc_start_failed_toast),
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
    }
}
