package com.mobileagent

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.util.concurrent.Executors
import kotlin.math.sqrt

/** Loads the offline speech model and the speaker-ID model once and shares them across the app. */
object VoiceModels {
    private const val TAG = "VoiceModels"
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile var model: Model? = null; private set
    @Volatile var speaker: SpeakerModel? = null; private set

    /** Calls [onReady] on the main thread. [speaker] may be null if the speaker model failed to load. */
    fun load(ctx: Context, onReady: (Model, SpeakerModel?) -> Unit, onError: (Exception) -> Unit) {
        val app = ctx.applicationContext
        worker.execute {
            try {
                val m = model ?: Model(StorageService.sync(app, "model-en-us", "model")).also { model = it }
                val s = speaker ?: try {
                    SpeakerModel(StorageService.sync(app, "model-spk", "model-spk")).also { speaker = it }
                } catch (e: Exception) {
                    Log.e(TAG, "speaker model failed to load", e); null
                }
                main.post { onReady(m, s) }
            } catch (e: Exception) {
                Log.e(TAG, "model load failed", e)
                main.post { onError(e) }
            }
        }
    }

    /** Grammar recognizer that only knows "friday" (plus "unknown"), optionally producing a voiceprint. */
    fun wakeRecognizer(m: Model, s: SpeakerModel?): Recognizer =
        Recognizer(m, 16000f, "[\"${WakeWordService.WAKE_WORD}\", \"[unk]\"]").also { r ->
            r.setWords(true) // per-word confidence, used to reject unsure matches
            if (s != null) r.setSpeakerModel(s)
        }
}

/** A heard utterance: the words and (if available) the voiceprint of whoever said them. */
class Heard(
    val text: String,
    val voiceprint: FloatArray?,
    /** Recognizer confidence (0..1) for the wake word; 1 when the recognizer gave no per-word detail. */
    val wakeConfidence: Float = 1f
) {
    private val tokens get() = text.split(" ").filter { it.isNotBlank() }

    val saidWakeWord get() = WakeWordService.WAKE_WORD in tokens

    /** True when the utterance was just "Friday" (not "Friday" inside a longer stretch of speech). */
    val wakeWordAlone get() = tokens.isNotEmpty() && tokens.all { it == WakeWordService.WAKE_WORD } && tokens.size <= 2

    companion object {
        fun parse(json: String?): Heard {
            if (json.isNullOrBlank()) return Heard("", null)
            return try {
                val o = JSONObject(json)
                val text = o.optString("text", o.optString("partial", ""))
                val arr = o.optJSONArray("spk")
                val vec = if (arr != null && arr.length() > 0) FloatArray(arr.length()) { arr.getDouble(it).toFloat() } else null
                val words = o.optJSONArray("result")
                var conf = 1f
                if (words != null) {
                    val confs = (0 until words.length()).map { words.getJSONObject(it) }
                        .filter { it.optString("word") == WakeWordService.WAKE_WORD }
                        .map { it.optDouble("conf", 1.0).toFloat() }
                    if (confs.isNotEmpty()) conf = confs.max()
                }
                Heard(text, vec, conf)
            } catch (_: Exception) {
                Heard("", null)
            }
        }
    }
}

/**
 * The owner's stored voiceprint (kept only on this phone) and the comparison against it.
 * Scores are cosine similarity: 1.0 = identical, around 0 = unrelated.
 */
object VoiceProfile {
    private const val TAG = "VoiceProfile"
    const val SAMPLES_NEEDED = 5

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("voice_profile", Context.MODE_PRIVATE)

    fun isEnrolled(ctx: Context) = samples(ctx).size >= 3

    /** Voice lock is on by default once a voice has been set up. */
    fun lockEnabled(ctx: Context) = isEnrolled(ctx) && prefs(ctx).getBoolean("lock", true)

    fun setLockEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("lock", on).apply()

    fun threshold(ctx: Context) = prefs(ctx).getFloat("threshold", 0.5f)

    fun samples(ctx: Context): List<FloatArray> {
        val raw = prefs(ctx).getString("samples", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val v = arr.getJSONArray(i)
                FloatArray(v.length()) { v.getDouble(it).toFloat() }
            }
        } catch (_: Exception) { emptyList() }
    }

    /** Saves the samples and picks a threshold from how similar the owner's own samples are to each other. */
    fun save(ctx: Context, samples: List<FloatArray>) {
        val arr = JSONArray()
        samples.forEach { v -> arr.put(JSONArray().apply { v.forEach { put(it.toDouble()) } }) }
        // Leave-one-out: how well each sample matches the average of the others.
        val selfScores = samples.indices.map { i ->
            cosine(samples[i], centroid(samples.filterIndexed { j, _ -> j != i }))
        }
        val threshold = ((selfScores.minOrNull() ?: 0.6f) - 0.10f).coerceIn(0.25f, 0.75f)
        Log.i(TAG, "enrolled ${samples.size} samples; self-scores=${selfScores.map { "%.2f".format(it) }} threshold=%.2f".format(threshold))
        prefs(ctx).edit()
            .putString("samples", arr.toString())
            .putFloat("threshold", threshold)
            .putBoolean("lock", true)
            .apply()
    }

    fun clear(ctx: Context) = prefs(ctx).edit().clear().apply()

    /** Similarity of [voiceprint] to the owner's voice, or null if no voice is set up. */
    fun score(ctx: Context, voiceprint: FloatArray): Float? {
        val s = samples(ctx)
        if (s.isEmpty()) return null
        return cosine(voiceprint, centroid(s))
    }

    private fun centroid(vs: List<FloatArray>): FloatArray {
        val c = FloatArray(vs.first().size)
        vs.forEach { v -> normalize(v).forEachIndexed { i, x -> c[i] += x } }
        return c
    }

    private fun normalize(v: FloatArray): FloatArray {
        val n = sqrt(v.fold(0f) { a, x -> a + x * x }).takeIf { it > 0f } ?: 1f
        return FloatArray(v.size) { v[it] / n }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return if (na == 0f || nb == 0f) 0f else dot / (sqrt(na) * sqrt(nb))
    }
}

/**
 * Records the owner saying "Friday" [VoiceProfile.SAMPLES_NEEDED] times and saves the voiceprint.
 * The wake-word listener must be stopped first (only one recorder can hold the mic).
 */
class VoiceEnroller(
    private val ctx: Context,
    private val onPrompt: (String) -> Unit,
    private val onDone: (success: Boolean, message: String) -> Unit
) : RecognitionListener {

    private val samples = mutableListOf<FloatArray>()
    private var service: SpeechService? = null
    private var finished = false

    fun start() {
        onPrompt("Loading voice models…")
        VoiceModels.load(ctx, { m, s ->
            if (s == null) { finish(false, "Speaker model could not be loaded."); return@load }
            try {
                service = SpeechService(VoiceModels.wakeRecognizer(m, s), 16000f).also { it.startListening(this) }
                promptNext()
            } catch (e: Exception) {
                finish(false, "Could not open the microphone: ${e.message}")
            }
        }, { e -> finish(false, "Could not load voice models: ${e.message}") })
    }

    fun cancel() = finish(false, "Voice setup cancelled.")

    private fun promptNext() =
        onPrompt("Say \"Friday\" in your normal voice, then pause.  (${samples.size + 1} of ${VoiceProfile.SAMPLES_NEEDED})")

    override fun onResult(hypothesis: String?) {
        if (finished) return
        val heard = Heard.parse(hypothesis)
        when {
            !heard.saidWakeWord -> if (heard.text.isNotBlank()) onPrompt("Didn't hear \"Friday\". Try again.  (${samples.size + 1} of ${VoiceProfile.SAMPLES_NEEDED})")
            heard.voiceprint == null -> onPrompt("Too short — say \"Friday\" a little slower.  (${samples.size + 1} of ${VoiceProfile.SAMPLES_NEEDED})")
            else -> {
                samples += heard.voiceprint
                if (samples.size >= VoiceProfile.SAMPLES_NEEDED) {
                    VoiceProfile.save(ctx, samples)
                    finish(true, "Your voice is set up. Friday will now only respond to you.")
                } else promptNext()
            }
        }
    }

    override fun onPartialResult(hypothesis: String?) {}
    override fun onFinalResult(hypothesis: String?) {}
    override fun onTimeout() {}
    override fun onError(e: Exception?) = finish(false, "Microphone error: ${e?.message}")

    private fun finish(success: Boolean, message: String) {
        if (finished) return
        finished = true
        service?.let { it.stop(); it.shutdown() }
        service = null
        onDone(success, message)
    }
}
