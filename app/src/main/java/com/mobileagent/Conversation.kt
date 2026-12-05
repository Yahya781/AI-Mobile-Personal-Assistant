package com.mobileagent

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.channels.Channel
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService

/**
 * Voice conversation mode, opened by "Friday".
 *
 *  - The mic keeps listening for the whole session, also while a task is running:
 *      "stop" stops the task; anything else is passed to the running agent (corrections,
 *      additions, questions, answers to its questions).
 *  - With no task running, what you say starts the next task / question, with the conversation
 *    so far as context, so follow-ups work without saying "Friday" again.
 *  - While Friday talks, the normal mic is paused (so it doesn't hear itself) and a small offline
 *    listener waits for "stop" / "Friday" to cut it off.
 *  - The session ends after [IDLE_MS] of silence with no task running.
 *
 * Runs on the main thread.
 */
class Conversation(private val svc: AgentService) {

    companion object {
        private const val TAG = "Conversation"
        private const val IDLE_MS = 10_000L
        private const val AFTER_SPEECH_MS = 350L

        private val STOP = Regex("(?i)^(please )?(stop|cancel|ruko|ruk jao|bas karo|band karo|rehne do|رکو|بس کرو|بند کرو|رہنے دو)( it| now| karo| please)?[.!]?$")
        private val GOODBYE = Regex("(?i)^(ok(ay)? )?(bye|goodbye|that'?s all|nothing|no thanks|thank you|thanks|shukriya|bas|khuda hafiz|allah hafiz|شکریہ|بس|خدا حافظ|اللہ حافظ)[.!]?$")
        private val LEADING_WAKE = Regex("(?i)^(hey |ok )?(friday|فرائیڈے)[,.!]?\\s*")
    }

    private val main = Handler(Looper.getMainLooper())
    private val speech: SpeechInput = AndroidSpeechInput(svc)

    /** Words the owner says while a task is running; the agent reads them between steps. */
    val inbox = Channel<String>(Channel.UNLIMITED)

    var active = false
        private set

    private var onEnd: (() -> Unit)? = null
    private var listening = false
    private var lastActivity = 0L
    private var listenStartedAt = 0L
    private var quickFailures = 0
    private val history = mutableListOf<String>()
    private var bargeIn: SpeechService? = null

    // Holding audio focus pauses (or quiets) videos/music while we talk, so their sound isn't
    // mistaken for the owner's words. They resume automatically when we release it.
    private val audio = svc.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build())
        .setOnAudioFocusChangeListener { }
        .build()

    private val idleCheck = object : Runnable {
        override fun run() {
            if (!active) return
            val busy = svc.isRunning || svc.speaker.speaking
            if (busy) touch()
            else if (SystemClock.elapsedRealtime() - lastActivity > IDLE_MS) { end(); return }
            main.postDelayed(this, 1000)
        }
    }

    init {
        svc.speaker.onSpeakingChanged = { talking -> onSpeakingChanged(talking) }
    }

    // ---- session -------------------------------------------------------------------------

    /** Opens a session. [onEnd] runs once it closes (used to hand the mic back to the wake word). */
    fun begin(onEnd: () -> Unit) {
        if (active) { onEnd(); return }
        if (!speech.isAvailable()) {
            svc.speaker.speak("Speech recognition is not available.")
            onEnd(); return
        }
        active = true
        this.onEnd = onEnd
        history.clear()
        while (inbox.tryReceive().isSuccess) { /* drop stale words */ }
        touch()
        audio.requestAudioFocus(focus)
        svc.overlay.status("Listening…")
        main.postDelayed(idleCheck, 1000)
        listen()
    }

    fun end() {
        if (!active) return
        Log.i(TAG, "session ended")
        active = false
        main.removeCallbacks(idleCheck)
        stopListening()
        stopBargeIn()
        audio.abandonAudioFocusRequest(focus)
        if (!svc.isRunning) svc.overlay.hide()
        val cb = onEnd
        onEnd = null
        cb?.invoke()
    }

    /** The last few exchanges, given to the agent as context for follow-up requests. */
    private fun historyText() = history.takeLast(12).joinToString("\n")

    private fun touch() { lastActivity = SystemClock.elapsedRealtime() }

    // ---- listening loop ------------------------------------------------------------------

    private fun listen() {
        if (!active || listening || svc.speaker.speaking) return
        listening = true
        listenStartedAt = SystemClock.elapsedRealtime()
        speech.start(
            languageTag = Prefs.languageTag(svc),
            onPartial = { text ->
                if (!active) return@start
                if (text == "Listening…") { if (!svc.isRunning) svc.overlay.status("Listening…") }
                else svc.overlay.status("🎤 $text")
            },
            onResult = { text ->
                listening = false
                quickFailures = 0
                handle(text)
                listenSoon(0)
            },
            onFailure = {
                // Silence / no match / recognizer busy: just listen again (backing off if it keeps failing fast).
                listening = false
                val fast = SystemClock.elapsedRealtime() - listenStartedAt < 1000
                quickFailures = if (fast) quickFailures + 1 else 0
                listenSoon(if (quickFailures > 3) 1500 else 250)
            }
        )
    }

    private fun listenSoon(delayMs: Long) = main.postDelayed({ listen() }, delayMs)

    private fun stopListening() {
        if (listening) speech.cancel()
        listening = false
    }

    private fun onSpeakingChanged(talking: Boolean) {
        if (!active) return
        touch()
        if (talking) {
            stopListening()     // must not transcribe its own voice
            startBargeIn()
        } else {
            stopBargeIn()
            listenSoon(AFTER_SPEECH_MS)
        }
    }

    // ---- what the owner said -------------------------------------------------------------

    private fun handle(raw: String) {
        val text = raw.replace(LEADING_WAKE, "").trim()
        if (text.isBlank()) return
        touch()
        Log.i(TAG, "owner said: $text (task running=${svc.isRunning})")

        if (svc.isRunning) {
            if (STOP.matches(text)) {
                history += "Owner: $text"
                history += "Friday: (stopped the task)"
                svc.stopTask(spoken = "Okay, stopped.")
                return
            }
            inbox.trySend(text)
            svc.overlay.status("Got it: $text")
            return
        }

        if (GOODBYE.matches(text)) {
            svc.speaker.speak(if (text.any { it in '؀'..'ۿ' }) "ٹھیک ہے" else "Okay.")
            main.postDelayed({ end() }, 1200)
            return
        }

        history += "Owner: $text"
        svc.startTask(text, historyText()) { result ->
            if (result.isNotBlank()) history += "Friday: $result"
            touch()
        }
    }

    // ---- interrupting Friday while it talks ------------------------------------------------

    private fun startBargeIn() {
        if (bargeIn != null) return
        val model = VoiceModels.model ?: return
        try {
            val rec = Recognizer(model, 16000f, "[\"stop\", \"friday\", \"[unk]\"]")
            bargeIn = SpeechService(rec, 16000f).also { it.startListening(bargeListener) }
        } catch (e: Exception) {
            Log.w(TAG, "barge-in listener unavailable", e)
        }
    }

    private fun stopBargeIn() {
        bargeIn?.let { it.stop(); it.shutdown() }
        bargeIn = null
    }

    private val bargeListener = object : RecognitionListener {
        private fun check(h: String?) {
            val words = Heard.parse(h).text.split(" ")
            if ("stop" in words || "friday" in words) {
                Log.i(TAG, "interrupted while speaking")
                main.post { svc.speaker.stop() } // speaking=false -> back to normal listening
            }
        }
        override fun onPartialResult(hypothesis: String?) = check(hypothesis)
        override fun onResult(hypothesis: String?) = check(hypothesis)
        override fun onFinalResult(hypothesis: String?) {}
        override fun onTimeout() {}
        override fun onError(e: Exception?) { main.post { stopBargeIn() } }
    }

    fun release() {
        end()
        speech.release()
    }
}
