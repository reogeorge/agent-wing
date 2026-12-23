# GeminiWings

A voice-guided Android phone assistant powered by the **Gemini API** (`gemini-2.5-flash`) and Android's `AccessibilityService`. Runs on unrooted Pixel phones with no ADB or PC required at runtime.

## Features
- **Observe → Think → Act loop** using the live UI tree (numbered nodes) plus on-demand JPEG screenshots (scaled to 720p).
- **Direct gestures & input**: tap nodes/coordinates, long-press, swipe, type text (with clipboard paste fallback), press `back`/`home`/`recents`/`enter`, and launch apps directly by name.
- **Voice control**: Android `SpeechRecognizer` + `TextToSpeech` for spoken commands, clarifying questions (`ask_user`), and spoken summaries (`done`).
- **Floating overlay pill** (`TYPE_ACCESSIBILITY_OVERLAY`): Speak button when idle, live step status + bright red **STOP** kill switch while running, and **CONFIRM / CANCEL** prompt for sensitive actions.
- **Quick Settings tile** to summon or hide the floating pill from anywhere.
- **Safety guardrails**: confirmation gate for irreversible actions (pay, send, delete, transfer, post, etc.), configurable sensitive-app blocklist (banking/UPI/password managers), and max-step loop cap.

## 1. Build the APK via GitHub Actions

1. Create a new empty repository on GitHub (e.g., `gemini-wings`).
2. From this folder in Termux, push the code:
   ```bash
   cd ~/gemini-wings
   git remote add origin https://github.com/<your-username>/gemini-wings.git
   git add .
   git commit -m "Initial GeminiWings v1"
   git push -u origin main
   ```
3. On GitHub, open the **Actions** tab → **Build Debug APK** → wait ~2 minutes.
4. Download the **`GeminiWings-debug-apk`** artifact zip, extract `app-debug.apk`, and install it on your Pixel 8.

## 2. One-Time Pixel 8 Setup

1. Open **GeminiWings**, paste your **Gemini API key** (from Google AI Studio), and tap **Save Settings**.
2. Tap **Grant Microphone Permission** and allow it.
3. Because Android restricts Accessibility for sideloaded APKs:
   - Go to **Settings → Apps → GeminiWings → ⋮ (top right) → Allow restricted settings**.
4. Return to **GeminiWings** → tap **Enable Accessibility Service** → turn on **GeminiWings**.
5. Pull down Quick Settings, tap the pencil icon, and add the **GeminiWings** tile (or just tap **Show Pill** in the app).

## 3. Usage

- **Voice**: Tap the Quick Settings tile (or **Show Pill**) → tap **Speak** → say what you want (e.g., *"Open YouTube and search lo-fi beats"*).
- **Text test**: Type a command in **Test with Text Command** inside the app and tap **Run Command**.
- **Emergency stop**: Tap the red **STOP** button on the floating pill at any time.

## Project Structure
- `app/src/main/java/com/geminiwings/app/service/WingsAccessibilityService.kt` — UI tree capture, `takeScreenshot()`, gestures, typing, app launcher.
- `app/src/main/java/com/geminiwings/app/overlay/FloatingOverlayManager.kt` — Draggable floating pill & confirmation controls.
- `app/src/main/java/com/geminiwings/app/voice/VoiceController.kt` — Android STT/TTS wrapper.
- `app/src/main/java/com/geminiwings/app/agent/GeminiClient.kt` — Gemini REST API client & function declarations.
- `app/src/main/java/com/geminiwings/app/agent/AgentLoop.kt` — Observe → Think → Act orchestration & state flow.
- `app/src/main/java/com/geminiwings/app/safety/SafetyGuard.kt` — App blocklist & confirmation heuristics.
- `app/src/main/java/com/geminiwings/app/tile/WingsTileService.kt` — Quick Settings tile.
- `app/src/main/java/com/geminiwings/app/ui/MainActivity.kt` — Compose setup screen, tester, and live execution log.
