package com.mobileagent

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * "Audio in, text out." Everything else only depends on this interface, so the MVP engine
 * (Android's SpeechRecognizer) can later be swapped for Whisper / Cloudflare / LiveKit / a realtime model.
 */
interface SpeechInput {
    fun isAvailable(): Boolean
    fun start(
        languageTag: String,
        onPartial: (String) -> Unit,
        onResult: (String) -> Unit,
        onFailure: (String) -> Unit
    )
    /** Stops listening without delivering a result. */
    fun cancel()
    fun release()
}

class AndroidSpeechInput(private val context: Context) : SpeechInput {
    private var recognizer: SpeechRecognizer? = null

    override fun isAvailable() = SpeechRecognizer.isRecognitionAvailable(context)

    override fun start(
        languageTag: String,
        onPartial: (String) -> Unit,
        onResult: (String) -> Unit,
        onFailure: (String) -> Unit
    ) {
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) onFailure("Didn't catch that.") else onResult(text)
            }
            override fun onPartialResults(partial: Bundle?) {
                partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
            }
            override fun onError(error: Int) = onFailure("Mic error ($error). Try again.")
            override fun onReadyForSpeech(params: Bundle?) { onPartial("Listening…") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        recognizer = r
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        })
    }

    override fun cancel() {
        recognizer?.cancel()
    }

    override fun release() {
        recognizer?.destroy()
        recognizer = null
    }
}
