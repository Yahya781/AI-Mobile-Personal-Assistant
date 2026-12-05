package com.mobileagent

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Reads replies aloud. Uses an Urdu voice for Urdu script (if the phone has one), English otherwise.
 * Reports when it starts/stops talking so the conversation can pause the mic (it must not hear itself).
 */
class Speaker(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var ready = false
    /** Text asked for before the TTS engine finished starting; spoken once it is ready. */
    @Volatile private var pending: String? = null
    @Volatile private var latestId = ""
    private var counter = 0

    @Volatile var speaking = false
        private set

    /** Called on the main thread with true when speech starts and false when it ends or is stopped. */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        val waiting = pending
        pending = null
        if (waiting != null) { if (ready) speak(waiting) else setSpeaking(false) }
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { if (utteranceId == latestId) setSpeaking(false) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { if (utteranceId == latestId) setSpeaking(false) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == latestId) setSpeaking(false) }
        })
    }

    @Synchronized
    fun speak(text: String) {
        if (text.isBlank()) return
        setSpeaking(true)
        if (!ready) { pending = text; return }
        val isUrdu = text.any { it in '؀'..'ۿ' }
        val result = tts.setLanguage(if (isUrdu) Locale("ur", "PK") else Locale.US)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.US) // no Urdu voice installed: still say something
        }
        latestId = "u${++counter}"
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, latestId) != TextToSpeech.SUCCESS) setSpeaking(false)
    }

    /** Cuts off whatever is being said (used when the owner interrupts). */
    fun stop() {
        pending = null
        latestId = ""
        tts.stop()
        setSpeaking(false)
    }

    private fun setSpeaking(value: Boolean) {
        if (speaking == value) return
        speaking = value
        main.post { onSpeakingChanged?.invoke(value) }
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }
}
