# Mobile Agent

Voice-controlled Android agent. You speak a task (English / Urdu); Claude reads the screen of
other apps through an Accessibility Service and taps/types to get it done.

```
Mic -> SpeechRecognizer -> Agent loop (Claude, tool use)
                              ^                |
                  screen text |                v  tap / type / scroll / open_app
                       AgentService (Accessibility)  ->  other apps (Bykea, JazzCash, ...)
```

## Run it
1. Open this folder in **Android Studio** (let it sync; it will fetch Gradle 8.9).
2. Create `local.properties` next to `settings.gradle.kts` (Android Studio usually creates it with `sdk.dir`) and add:
   `ANTHROPIC_API_KEY=sk-ant-...`
3. Run on your phone (USB debugging on).
4. In the app tap **Enable accessibility service**, turn on *Mobile Agent*.
   On Android 13+ you may first need: App info -> ⋮ -> *Allow restricted settings*.
5. Tap the mic: "Open Bykea and book a ride to Gulberg".

## Safety design
- `confirm_with_user` is required (by the system prompt) before any money / booking / send step; a native overlay with Confirm/Cancel is shown.
- Password/PIN fields are hidden from the model and `type_text` refuses them; `handoff_to_user` lets you type the PIN yourself.
- A floating **STOP** button is always on screen while the agent works.
- The API key is compiled into the APK: fine for personal use, but move calls behind your own server before sharing the app.

## Known limits / next steps
- Apps that block accessibility or draw custom UI (some banking/Flutter/game screens) show an empty tree -> add screenshot (vision) fallback.
- `SpeechRecognizer` is one language at a time (toggle in the app); Roman Urdu works best with English selected.
- Ideas: wake-word / hold-to-talk button overlay, task history, per-app allowlist.
