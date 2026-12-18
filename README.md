# Jarvis for Android

A personal voice assistant with a custom wake word that works with the app closed.

## Install
1. Open the **Releases** page of this repository on your phone and download `Jarvis.apk` from the latest build.
2. Open it and allow "Install unknown apps" for your browser when asked.
3. Open **Jarvis** and work through the settings from top to bottom.

## Setup order
1. **Setup:** allow microphone, contacts, calls, SMS and notifications; allow "show over other apps"; allow background running.
2. **Name and wake word:** for example "hey jarvis". Tap **Save settings**.
3. **AI brains:** paste at least one key (Gemini and Groq are free). Save.
4. **Voiceprint:** record your voice 3 times, test it, then switch on "Only wake for my voice".
5. **Security:** set an app PIN and a secret passphrase.
6. Tap **Start listening**.

## Features
- Custom wake word, offline detection (Vosk), screen on or off
- Voiceprint so it wakes only for the owner
- Fingerprint/face, app PIN or spoken passphrase before calls and messages
- Locked-phone limits: only safe commands until you unlock
- Brains: Gemini, Claude, ChatGPT and Groq, with automatic fallback
- Phone actions: calls, SMS, WhatsApp, open any app, alarms, timers, flashlight, volume, navigation, YouTube, music, web, settings
- English, Telugu, Hindi and more; a translator mode
- Memory: "remember that…", "forget…"

## Notes
- Android 14+ needs one tap after a phone restart to turn the microphone back on (a notification asks).
- Always-on listening uses some battery.
- Settings and keys are stored with Android's encrypted storage.
