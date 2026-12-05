# AI Mobile Personal Assistant ("Friday")

A voice-controlled AI agent for Android. Say **"Friday"**, then tell it what you want in English, Urdu or
Roman Urdu. It operates your other apps for you, such as booking a ride, sending a message or opening
something, and it talks back while it works.

Under the hood, Claude reads the screen of whatever app is open (through an Android Accessibility
Service) and decides what to tap, type or scroll, step by step, until the task is done.

> Status: **early MVP / personal prototype**. It works end-to-end on a real phone (Infinix, Android 11)
> but needs a lot of iteration. Expect rough edges.

---

## What it can do

- **Wake word "Friday"**: always listening, fully offline on the phone (Vosk). No button needed.
- **Owner-only voice lock**: you record your voice once, and after that only you can wake it. Anyone else hears
  *"You are not my owner."* Voice ID runs offline; your voiceprint never leaves the phone.
- **Controls any app**: opens apps, reads the screen, taps, types, scrolls, goes back or home.
- **Conversation mode**, similar to a voice assistant:
  - It keeps listening while it works. Say *"stop"*, correct it (*"no, Gulberg, not Garden Town"*),
    or add things (*"also message Ali after"*).
  - When it's unsure, it asks you out loud and you just answer.
  - Follow-ups work for about 10 seconds after each reply without saying "Friday" again.
  - Say *"stop"* or *"Friday"* to cut it off while it's talking.
- **Ignores videos and music**: it won't wake from a YouTube video saying "Friday", and it pauses
  media while you're talking to it.
- **Two-model brain**: **Claude Haiku** handles most steps (fast and cheap). If it struggles or the task runs long,
  **Claude Sonnet** takes over.

## Safety design

Money and irreversible actions are guarded **in code**, not only by the prompt.

- **Final actions need your tap.** Taps on buttons like *Confirm, Pay, Send, Book, Order, Transfer*
  (in English and Urdu) are blocked until you approve them on an on-screen Confirm/Cancel card.
  One approval covers one action. Voice can **never** approve a payment.
- **Never touches PINs, passwords or OTPs.** These fields are hidden from the AI and typing into them is refused.
  The agent hands over to you to enter them yourself.
- **Always-visible STOP button** while the agent works. Saying "stop" works too.
- **Ignores instructions found on screens or in messages**, so a malicious message can't take control.
- **The voice check is a filter, not real security.** A recording of your voice could pass it,
  which is why money steps always need a physical tap.

## How it works

```text
"Friday" ── Vosk wake word (offline) ── owner voice check (offline speaker ID)
     │
     ▼
Conversation (Android SpeechRecognizer, keeps listening, barge-in, follow-ups)
     │  your words
     ▼
Agent loop ── Claude (Haiku → Sonnet) with tools:
     │          open_app · tap · type_text · scroll · back · home · wait
     │          say · ask_user · confirm_with_user · handoff_to_user · finish
     ▼
AgentService (Accessibility) ── reads screen as numbered element list ── taps/types in other apps
     │
     ▼
Speaker (Android TTS) + Overlay (status pill, STOP, Confirm card)
```

### Code map (`app/src/main/java/com/mobileagent/`)

| File | What it does |
|---|---|
| `Agent.kt` | The brain: prompt, tools, step loop, Claude API calls, money/final-action guard, Haiku→Sonnet escalation |
| `AgentService.kt` | Accessibility service: reads the screen, taps, types, scrolls, opens apps; runs tasks |
| `ScreenReader.kt` | Turns the screen into a compact numbered list the model can read (password fields hidden) |
| `Conversation.kt` | Voice session: continuous listening, mid-task input, follow-ups, barge-in, media pause |
| `WakeWordService.kt` | Always-on "Friday" listener (foreground service) + owner check + false-trigger filters |
| `VoiceId.kt` | Vosk model loading, voiceprint enrollment, owner-voice matching |
| `Speaker.kt` / `SpeechInput.kt` | Text-to-speech / speech-to-text |
| `Overlay.kt` | Floating status pill, STOP button, Confirm / hand-off card |
| `MainActivity.kt` | Setup screen: enable service, language, wake word, voice setup, test tasks |

## Setup

You don't need Android Studio. The Gradle wrapper and Android SDK command-line tools are enough.

1. **Requirements:** JDK 17, Android SDK (platform 35), a phone with USB debugging on.
2. **Create `local.properties`** in the project root (it is git-ignored, so never commit it):
   ```properties
   sdk.dir=C\:\\path\\to\\Android\\Sdk
   ANTHROPIC_API_KEY=sk-ant-...
   # optional: route API calls through your own proxy
   # ANTHROPIC_BASE_URL=https://your-worker.example.workers.dev
   ```
3. **Build and install:**
   ```bash
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
4. **On the phone, open Mobile Agent:**
   1. Tap **Enable accessibility service** and turn on *Mobile Agent*.
      (On Android 13+ you may first need App info → ⋮ → *Allow restricted settings*.)
   2. Allow the microphone. The "Friday is listening" notification appears.
   3. Optional: tap **Set up my voice** and say "Friday" 5 times to turn on the owner-only voice lock.
5. **Try it:** say *"Friday"*, pause for the beep, then *"Open WhatsApp"* or *"Book a Bykea to Gulberg"*.

The offline voice models (Vosk small English ≈ 70 MB, speaker ID ≈ 15 MB) are included in `app/src/main/assets/`.

## Known limits

- **Android only.** iOS doesn't allow one app to control others.
- **Some screens are invisible to it.** Apps that block accessibility or draw custom UI (some banking, Flutter or game screens) show an empty screen to the agent.
  A screenshot/vision fallback is planned.
- **Command recognition uses Google's recognizer** (needs internet, one language at a time). "Friday" and voice ID are offline.
- **The phone must be unlocked** for tasks. Unlocking by voice is deliberately not supported (see Safety).
- **The API key is compiled into the app.** That's fine for personal use, but put calls behind your own server before sharing the APK.
- **The wake word needs the app opened once after a reboot.**

## Roadmap

- [ ] Learning from feedback: lessons memory ("that was wrong, choose Bike"), self-review after tasks
- [ ] Learned shortcuts: replay tasks that succeeded the same way, without AI
- [ ] Task logging, as a dataset for a future small on-device model
- [ ] Code reorganisation into `agent/`, `phone/`, `voice/`, `ui/` packages
- [ ] Screenshot (vision) fallback for unreadable screens
- [ ] Fingerprint-to-continue when the phone is locked; Smart Lock guidance
- [ ] Better speech: Whisper for mixed Urdu/English, voice check on the full command
- [ ] Backend (Cloudflare Worker) to keep the API key off the phone
