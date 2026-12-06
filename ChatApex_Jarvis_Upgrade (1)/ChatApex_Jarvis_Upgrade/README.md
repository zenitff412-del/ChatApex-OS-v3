# ChatApex OS — JARVIS Mark VII Upgrade Package

## Folder Structure
- `data/ApiConfigManager.kt` — Local preferences & API key storage (`GROQ`, `GEMINI`, `OPENROUTER`)
- `voice/JarvisVoiceEngine.kt` — Zero-beep mic muting, Hinglish auto-correction, and sentence-streaming fast TTS
- `service/JarvisBackgroundService.kt` — Low-RAM `START_STICKY` foreground service for fast wake-word listening
- `ui/JarvisHudScreen.kt` — Animated JARVIS Arc-Reactor HUD interface
- `ui/JarvisSettingsScreen.kt` — Clean 2-tab settings with a dedicated **API & Models** vault
- `manifest/AndroidManifest_Snippet.xml` — Required permissions and foreground service declaration
