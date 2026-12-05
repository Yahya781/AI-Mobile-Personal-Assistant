package com.mobileagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import org.vosk.Model
import org.vosk.SpeakerModel
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService

/**
 * Always listens (offline, on the phone) for the wake word "Friday".
 * On hearing it: beep, hand the mic to the command recognizer, then resume listening.
 * Saying "Friday" while a task is running stops that task.
 * If the owner's voice is set up (voice lock), "Friday" only counts when the voiceprint matches.
 */
class WakeWordService : Service(), RecognitionListener {

    companion object {
        private const val TAG = "WakeWord"
        private const val CHANNEL = "wake_word"
        private const val NOTIFICATION_ID = 7
        const val WAKE_WORD = "friday"
        /** Minimum recognizer confidence for "Friday" (0..1). */
        private const val MIN_CONFIDENCE = 0.75f
        /** Added to the voice threshold while a video / music is playing. */
        private const val MEDIA_EXTRA_STRICTNESS = 0.08f

        @Volatile var isRunning = false
            private set

        fun start(ctx: Context) {
            val i = Intent(ctx, WakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, WakeWordService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var speakerModel: SpeakerModel? = null
    private var voiceLock = false
    private var listener: SpeechService? = null
    private var handlingWake = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
        isRunning = true
        // Copies the bundled models out of the APK once, then loads them.
        VoiceModels.load(this,
            { m, s -> model = m; speakerModel = s; startListening() },
            { stopSelf() })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        isRunning = false
        main.removeCallbacksAndMessages(null)
        stopListening()
        super.onDestroy()
    }

    // ---- listening -----------------------------------------------------------------------

    private fun startListening() {
        val m = model ?: return
        if (listener != null) return
        try {
            // A tiny grammar: only "friday" or "unknown" — cheap and reduces false triggers.
            voiceLock = VoiceProfile.lockEnabled(this) && speakerModel != null
            val rec = VoiceModels.wakeRecognizer(m, if (voiceLock) speakerModel else null)
            listener = SpeechService(rec, 16000f).also { it.startListening(this) }
        } catch (e: Exception) {
            Log.e(TAG, "cannot start mic", e)
            main.postDelayed({ startListening() }, 3000)
        }
    }

    /** Fully releases the mic so the command recognizer can use it. */
    private fun stopListening() {
        listener?.let { it.stop(); it.shutdown() }
        listener = null
    }

    // Decide on the full utterance (not partials): only then do we know "Friday" was said on its own,
    // how confident the match is, and (with voice lock) whose voice it was.
    override fun onPartialResult(hypothesis: String?) {}
    override fun onResult(hypothesis: String?) = check(hypothesis)
    override fun onFinalResult(hypothesis: String?) {}
    override fun onTimeout() {}
    override fun onError(e: Exception?) {
        Log.e(TAG, "listener error", e)
        stopListening()
        main.postDelayed({ startListening() }, 2000)
    }

    private fun check(hypothesis: String?) {
        val heard = Heard.parse(hypothesis)
        if (!heard.saidWakeWord) return
        // Video / music playing through the speaker is the main source of false wakes.
        val mediaPlaying = getSystemService(AudioManager::class.java).isMusicActive
        val conf = heard.wakeConfidence

        // 1. "Friday" must be said on its own (people pause after it; speech in a video is continuous)
        //    and recognized confidently.
        if (!heard.wakeWordAlone || conf < MIN_CONFIDENCE) {
            Log.i(TAG, "ignored: text='${heard.text}' alone=${heard.wakeWordAlone} conf=%.2f media=$mediaPlaying".format(conf))
            return
        }
        if (!voiceLock) { onWake(); return }

        // 2. Owner check, stricter while media is playing.
        val score = heard.voiceprint?.let { VoiceProfile.score(this, it) }
        val threshold = VoiceProfile.threshold(this) + if (mediaPlaying) MEDIA_EXTRA_STRICTNESS else 0f
        Log.i(TAG, "wake word heard; conf=%.2f voice score=${score?.let { "%.2f".format(it) } ?: "none"} threshold=%.2f media=$mediaPlaying".format(conf, threshold))
        when {
            score != null && score >= threshold -> onWake()
            mediaPlaying -> {} // probably the video talking: ignore silently
            else -> rejectVoice(tooShort = score == null)
        }
    }

    private var lastRejectAt = 0L

    /** Tells a stranger (out loud) that Friday only works for its owner. Rate-limited so it can't be spammed. */
    private fun rejectVoice(tooShort: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastRejectAt < 5000) return
        lastRejectAt = now
        val urdu = Prefs.languageTag(this).startsWith("ur")
        val line = when {
            tooShort && urdu -> "معاف کیجیے، میں آواز نہیں پہچان سکا۔ دوبارہ فرائیڈے کہیں۔"
            tooShort -> "Sorry, I couldn't check your voice. Please say Friday again."
            urdu -> "آپ میرے مالک نہیں ہیں۔"
            else -> "You are not my owner."
        }
        val agent = AgentService.instance ?: return
        if (agent.isRunning) return // never interrupt a task the owner started
        agent.speaker.speak(line)
        agent.overlay.status(if (tooShort) "Voice not clear — say \"Friday\" again" else "Not the owner's voice")
        agent.overlay.hideStatusLater()
    }

    private fun onWake() {
        if (handlingWake) return
        handlingWake = true
        stopListening()

        val agent = AgentService.instance
        if (agent == null) {
            Log.w(TAG, "wake word heard but accessibility service is off")
            resumeSoon()
            return
        }
        beep()
        // Small gap so the beep isn't captured as part of the command.
        main.postDelayed({ agent.listenForCommand { resumeSoon() } }, 250)
    }

    private fun resumeSoon() {
        main.postDelayed({ handlingWake = false; startListening() }, 600)
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            main.postDelayed({ tg.release() }, 400)
        } catch (_: Exception) {}
    }

    // ---- foreground notification (Android requires it for always-on mic) -----------------

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Wake word", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Friday is listening")
            .setContentText("Say \"Friday\" and then your task")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }
}
