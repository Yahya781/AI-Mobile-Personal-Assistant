package com.mobileagent

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Minimal control screen: enable the service, pick a language, tap the mic (or type) and give a task. */
class MainActivity : Activity() {

    private val languages = Prefs.LANGUAGES
    private var langIndex = 0

    private lateinit var status: TextView
    private lateinit var mic: Button
    private lateinit var typed: EditText
    private lateinit var speech: SpeechInput
    private lateinit var wakeButton: Button
    private lateinit var voiceSetupButton: Button
    private lateinit var voiceLockButton: Button
    private var enroller: VoiceEnroller? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speech = AndroidSpeechInput(this)
        langIndex = Prefs.languageIndex(this)

        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad * 2, pad, pad)
        }

        root.addView(TextView(this).apply { text = "Mobile Agent"; textSize = 28f })

        status = TextView(this).apply { textSize = 16f; setPadding(0, pad / 2, 0, pad / 2) }
        root.addView(status)

        root.addView(Button(this).apply {
            text = "1. Enable accessibility service"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })

        root.addView(Button(this).apply {
            text = "Language: ${languages[langIndex].first}"
            setOnClickListener {
                langIndex = (langIndex + 1) % languages.size
                Prefs.setLanguageIndex(this@MainActivity, langIndex)
                text = "Language: ${languages[langIndex].first}"
            }
        })

        wakeButton = Button(this).apply {
            setOnClickListener {
                val on = !Prefs.wakeWordEnabled(this@MainActivity)
                Prefs.setWakeWordEnabled(this@MainActivity, on)
                if (on) ensureWakeWord() else WakeWordService.stop(this@MainActivity)
                refreshWakeButton()
            }
        }
        root.addView(wakeButton)

        voiceSetupButton = Button(this).apply { setOnClickListener { toggleVoiceSetup() } }
        root.addView(voiceSetupButton)

        voiceLockButton = Button(this).apply {
            setOnClickListener {
                VoiceProfile.setLockEnabled(this@MainActivity, !VoiceProfile.lockEnabled(this@MainActivity))
                restartWakeWord()
                refreshVoiceButtons()
            }
        }
        root.addView(voiceLockButton)

        mic = Button(this).apply {
            text = "🎤  Tap and speak a task"
            textSize = 20f
            setOnClickListener { startListening() }
        }
        root.addView(mic, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, pad * 4))

        typed = EditText(this).apply {
            hint = "…or type a task (e.g. Book a Bykea to Gulberg)"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        root.addView(typed)
        root.addView(Button(this).apply {
            text = "Run typed task"
            setOnClickListener { runTask(typed.text.toString()) }
        })

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        status.text = if (AgentService.instance != null) "Service is ON. Ready."
        else "Service is OFF — enable it in Accessibility settings first."
        if (Prefs.wakeWordEnabled(this) && enroller == null) ensureWakeWord()
        refreshWakeButton()
        refreshVoiceButtons()
    }

    // ---- owner voice ---------------------------------------------------------------------

    private fun refreshVoiceButtons() {
        val enrolled = VoiceProfile.isEnrolled(this)
        voiceSetupButton.text = when {
            enroller != null -> "Cancel voice setup"
            enrolled -> "Owner voice: set up ✓ (tap to re-record)"
            else -> "Set up my voice (owner only)"
        }
        voiceLockButton.isEnabled = enrolled && enroller == null
        voiceLockButton.text = if (VoiceProfile.lockEnabled(this)) "Voice lock: ON — only you can wake Friday"
        else "Voice lock: OFF — anyone can wake Friday"
    }

    private fun toggleVoiceSetup() {
        enroller?.let { it.cancel(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
            return
        }
        // Only one recorder can hold the mic, so pause the "Friday" listener during setup.
        WakeWordService.stop(this)
        enroller = VoiceEnroller(this,
            onPrompt = { status.text = it },
            onDone = { _, message ->
                enroller = null
                status.text = message
                refreshVoiceButtons()
                restartWakeWord()
            }
        ).also { it.start() }
        refreshVoiceButtons()
    }

    /** Restarts the listener so it picks up voice-lock changes. */
    private fun restartWakeWord() {
        if (!Prefs.wakeWordEnabled(this)) return
        WakeWordService.stop(this)
        status.postDelayed({ ensureWakeWord() }, 500)
    }

    /** Starts the "Friday" listener (needs the mic permission; must be started while the app is open). */
    private fun ensureWakeWord() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        if (!WakeWordService.isRunning) WakeWordService.start(this)
    }

    private fun refreshWakeButton() {
        wakeButton.text = if (Prefs.wakeWordEnabled(this)) "Wake word \"Friday\": ON" else "Wake word \"Friday\": OFF"
    }

    override fun onDestroy() {
        enroller?.cancel()
        speech.release()
        super.onDestroy()
    }

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        if (!speech.isAvailable()) {
            Toast.makeText(this, "No speech recognition service on this phone", Toast.LENGTH_LONG).show()
            return
        }
        mic.isEnabled = false
        // Free the mic from the "Friday" listener while this button is listening.
        WakeWordService.stop(this)
        val resumeWake = { if (Prefs.wakeWordEnabled(this)) ensureWakeWord() }
        speech.start(
            languageTag = languages[langIndex].second,
            onPartial = { status.text = it },
            onResult = { mic.isEnabled = true; resumeWake(); runTask(it) },
            onFailure = { mic.isEnabled = true; resumeWake(); status.text = it }
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (requestCode == 1 && granted) startListening()
        if (requestCode == 2 && granted) ensureWakeWord()
        if (requestCode == 3 && granted) toggleVoiceSetup()
    }

    private fun runTask(task: String) {
        val service = AgentService.instance
        if (service == null) {
            status.text = "Enable the accessibility service first."
            return
        }
        if (task.isBlank()) return
        status.text = "Task: $task"
        service.startTask(task)
    }
}
