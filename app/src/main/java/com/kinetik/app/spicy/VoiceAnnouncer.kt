package com.kinetik.app.spicy

import android.content.Context
import android.speech.tts.TextToSpeech
import com.kinetik.app.R
import com.kinetik.app.data.AppPrefs
import com.kinetik.app.ui.LocaleHelper
import java.util.Locale

class VoiceAnnouncer(
    context: Context,
    private val prefs: AppPrefs
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = false
    private var lastLangTag: String = ""

    init {
        runCatching {
            tts = TextToSpeech(appContext, this)
        }
    }

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (ready) {
            syncLanguage()
        }
    }

    private fun syncLanguage() {
        val engine = tts ?: return
        val tag = prefs.languageTag
        if (tag == lastLangTag) return
        lastLangTag = tag
        val desired = if (tag == "tr") Locale("tr", "TR") else Locale.US
        val res = runCatching { engine.setLanguage(desired) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            runCatching { engine.setLanguage(Locale.getDefault()) }
        }
    }

    fun speak(event: SpicyNavigator.VoiceEvent) {
        if (!prefs.spicyVoiceEnabled || !ready) return
        syncLanguage()
        val locCtx = LocaleHelper.wrapContext(appContext, prefs.languageTag)
        val text = when (event) {
            is SpicyNavigator.VoiceEvent.PreTurn -> {
                val rounded = ((event.distM + 5) / 10) * 10
                locCtx.getString(
                    R.string.spicy_tts_pre_turn,
                    rounded.coerceAtLeast(10),
                    maneuverLabel(locCtx, event.maneuver)
                )
            }
            is SpicyNavigator.VoiceEvent.TurnNow -> {
                locCtx.getString(R.string.spicy_tts_turn_now, maneuverLabel(locCtx, event.maneuver))
            }
            is SpicyNavigator.VoiceEvent.OffRoute -> {
                locCtx.getString(R.string.spicy_tts_off_route, event.distM)
            }
            SpicyNavigator.VoiceEvent.BackOnRoute -> {
                locCtx.getString(R.string.spicy_tts_back_on_route)
            }
            is SpicyNavigator.VoiceEvent.PauseTransfer -> {
                locCtx.getString(R.string.spicy_tts_pause_transfer, event.completedStroke, event.totalStrokes)
            }
            SpicyNavigator.VoiceEvent.Arrived -> {
                locCtx.getString(R.string.spicy_tts_arrived)
            }
        }
        runCatching {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "spicy_${System.currentTimeMillis()}")
        }
    }

    fun speakTest(enabledText: String) {
        if (!prefs.spicyVoiceEnabled || !ready) return
        syncLanguage()
        runCatching {
            tts?.speak(enabledText, TextToSpeech.QUEUE_FLUSH, null, "spicy_toggle")
        }
    }

    fun shutdown() {
        ready = false
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    companion object {
        fun maneuverArrow(maneuver: ManeuverType?): String = when (maneuver) {
            ManeuverType.SLIGHT_LEFT -> "↖"
            ManeuverType.TURN_LEFT -> "←"
            ManeuverType.SHARP_LEFT -> "↙"
            ManeuverType.SLIGHT_RIGHT -> "↗"
            ManeuverType.TURN_RIGHT -> "→"
            ManeuverType.SHARP_RIGHT -> "↘"
            ManeuverType.U_TURN -> "↺"
            ManeuverType.PAUSE_TRANSFER -> "⏸"
            ManeuverType.ARRIVE -> "★"
            ManeuverType.START, ManeuverType.STRAIGHT, null -> "↑"
        }

        fun maneuverLabel(context: Context, maneuver: ManeuverType?): String = when (maneuver) {
            ManeuverType.SLIGHT_LEFT -> context.getString(R.string.spicy_turn_slight_left)
            ManeuverType.TURN_LEFT -> context.getString(R.string.spicy_turn_left)
            ManeuverType.SHARP_LEFT -> context.getString(R.string.spicy_turn_sharp_left)
            ManeuverType.SLIGHT_RIGHT -> context.getString(R.string.spicy_turn_slight_right)
            ManeuverType.TURN_RIGHT -> context.getString(R.string.spicy_turn_right)
            ManeuverType.SHARP_RIGHT -> context.getString(R.string.spicy_turn_sharp_right)
            ManeuverType.U_TURN -> context.getString(R.string.spicy_turn_uturn)
            ManeuverType.PAUSE_TRANSFER -> context.getString(R.string.spicy_turn_pause_transfer)
            ManeuverType.ARRIVE -> context.getString(R.string.spicy_turn_arrive)
            ManeuverType.START, ManeuverType.STRAIGHT, null -> context.getString(R.string.spicy_turn_straight)
        }
    }
}
