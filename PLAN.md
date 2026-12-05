# Mobile Agent: Full Plan

A voice-controlled Android agent. You speak a task in English or Urdu, and the phone carries it out in other apps (book a Bykea, send money, and so on). It feels hands-free, like Alexa, with safety checks around anything involving money.

---

## 1. Decisions made

| Topic | Decision | Why |
|---|---|---|
| Platform | **Android only** | iOS does not let one app tap through other apps |
| Language / tooling | **Kotlin, Android Studio** | The core is native Android (Accessibility Service, overlay), and React Native would only add a bridge |
| Screen control | **Accessibility Service** | Works on any app with no APIs or partnerships |
| Decision-making | **Hybrid**: saved scripts first, Claude (AI) as fallback | Scripts are fast and free, and AI handles anything new |
| Voices | **English + Urdu** (Roman Urdu works best with English selected) | Matches how the owner speaks |
| Hands-free use | Wake word, floating mic bubble, assistant launch | Needed for an Alexa-like experience |
| Who can command it | **Owner's voice only** (speaker verification) | Stops other people in the room from giving commands |

---

## 2. Architecture

```
Wake word / bubble / assistant button
        |
Own mic capture (AudioRecord)
        |-- Speaker verification (is this the owner?)
        '-- Speech-to-text (English / Urdu)
        |
Router
        |-- Saved script matches?  -> ScriptRunner (fast, free)
        '-- Otherwise              -> Agent loop (Claude, tool use)
        |
Actions via AgentService (Accessibility): open_app, tap, type, scroll, back, home
        |
Safety layer (plain code): confirm, PIN hand-off, STOP button
        |
Spoken progress / result (TTS)
```

### Components

| Component | Status | Role |
|---|---|---|
| `MainActivity` | Done | Enable service, language toggle, mic and typed-task entry |
| `AgentService` | Done | Accessibility service: reads screen, taps, types, scrolls, opens apps |
| `ScreenReader` | Done | Numbered text view of the screen, hides password fields |
| `Agent` | Done | Claude loop with tool use (`claude-sonnet-5-5`) |
| `Overlay` | Done | Floating STOP button and Confirm/Cancel box |
| `Speaker` | Done | Text-to-speech, Urdu voice for Urdu script |
| Voice service | Planned | Foreground service for mic, wake word and floating bubble |
| `Recorder` / `ScriptStore` / `ScriptRunner` | Planned | Learn, store and replay repeated tasks |
| Speaker verification | Planned | Owner-only voice gate |
| Safety layer in code | Planned | Move the confirm rule out of the prompt into enforced code |

---

## 3. Build phases

### Phase 1: Foundation (done)
- Project scaffold, accessibility service, Claude tool-use loop
- Typed and spoken tasks, confirm overlay, STOP button
- **Next action:** open in Android Studio, add `ANTHROPIC_API_KEY` to `local.properties`, run on the phone, fix any build errors, then test one Bykea task end to end

### Phase 2: Hands-free voice
- Foreground service holding the mic (Android 14+ needs a visible notification)
- Floating mic bubble that works over any app
- Option to launch as the phone's default assistant (power-button long press)
- Wake word on-device (for example Picovoice Porcupine, custom word, offline)
- Speak a short acknowledgement immediately ("Okay, booking your Bykea")
- Keep the screen awake while a task runs

### Phase 3: Own audio and speech-to-text
- Capture audio with `AudioRecord` instead of `SpeechRecognizer`
- Speech-to-text: **open decision**, on-device Whisper (private, offline, weaker Urdu) or a cloud service (better Urdu, needs internet)
- This is also the base for speaker verification

### Phase 4: Learn repeated tasks (hybrid scripts)
1. **Record**: log each successful run as steps, storing elements by text/id/type, not by index
2. **Generalize**: one extra Claude call turns a run into a template with blanks (e.g. `bykea_ride(destination)`), with a name and English/Urdu example phrases
3. **Match**: on each request, check saved scripts first
4. **Replay**: run steps by finding elements; on failure fall back to Claude, then update the script
5. **Promote**: save a script only after the task has succeeded twice
6. **"My scripts" screen**: review, approve, disable, delete. New scripts start unapproved.

### Phase 5: Owner-only voice
- Enrollment: read about 5 short phrases (works in either language)
- On-device speaker model (ECAPA-TDNN / WeSpeaker via ONNX, or Picovoice Eagle)
- Check each command against the stored voiceprint; ignore it if the score is below threshold
- Tune the threshold to prefer "ask again" over letting the wrong person in

### Phase 6: Polish
- Task history, saved places and contacts
- Per-app allowlist
- Screenshot (vision) fallback for screens the accessibility tree can't read
- Move the Claude call behind your own server before sharing the app with anyone

---

## 4. Safety rules (non-negotiable)

1. **Confirm before irreversible steps.** Any booking, money transfer, payment, order or sent message shows a native Confirm/Cancel box. Today this is in Claude's instructions; Phase 2/6 moves it into enforced code.
2. **No secrets in the agent.** It never types PINs, OTPs, passwords or card numbers. It hands over to you at those steps, and password fields are hidden from the model.
3. **Voice cannot approve money.** Confirm must be an on-screen tap, never a spoken "yes".
4. **Fresh details every time.** Amounts and recipients come from what you say now, never copied from a saved script.
5. **Always stoppable.** A floating STOP button is visible while the agent works.
6. **Don't store the phone's passcode** in the app (see section 5).
7. **Treat app screens as untrusted.** Instructions appearing inside apps or messages are ignored.
8. **Key hygiene.** The API key is compiled into the APK, so it is for personal use only until a server proxy exists.

---

## 5. Limits and how we handle them

| Limit | Handling |
|---|---|
| Phone must be unlocked for the agent to act | Use **Smart Lock** (trusted place / on-body detection), or a dedicated spare phone with a swipe-only lock |
| Android blocks automation of the PIN pad, and fingerprint/face can't be automated | Don't store the passcode; the agent says "please unlock" when needed |
| Some banking apps block accessibility or draw custom UI | Screenshot fallback; for payments the user may do the final tap |
| Speaker verification can be fooled by a recording or voice clone | Treat it as a convenience filter; money still needs an on-screen Confirm |
| Voice match can reject you when ill or in a noisy room | Threshold tuned toward "ask again" |
| `SpeechRecognizer` handles one language at a time | Language toggle now; fixed once we own the audio in Phase 3 |
| Scripts break when an app updates its layout | Fall back to Claude, then re-learn |
| AI steps take about 2-4 s each | Saved scripts for common tasks; spoken progress while it works |
| Always-on listening uses battery | On-device wake word keeps the cost modest |

---

## 6. Open questions

1. **Main phone or dedicated agent phone?** This decides how strict the safety layer must be.
2. **Speech-to-text: on-device or cloud?**
3. **Wake word:** which phrase, or start with just the bubble and assistant button?
4. **Top 2-3 everyday tasks** (for example Bykea to a saved place, send to a saved contact) so scripts can be tested on real flows first.

---

## 7. Next steps

1. Run Phase 1 on the phone and report build or runtime errors
2. Start Phase 2 (foreground service, bubble, assistant launch)
3. Answer open questions 2 and 3 before Phase 3
