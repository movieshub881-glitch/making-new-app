# NovaHelper

`NovaHelper` (`com.custom.novahelper`) is a minimal, native Kotlin + Jetpack Compose Android voice assistant that reads visible screen elements via `AccessibilityService`, sends screen JSON + your voice command to an external LLM REST API, and automates device actions (`click`, `clickByText`, `inputText`, `scroll`, `pressBack`, `pressHome`).

## Architecture

- [AndroidManifest.xml](app/src/main/AndroidManifest.xml) & [nova_accessibility_config.xml](app/src/main/res/xml/nova_accessibility_config.xml): Accessibility, audio (`RECORD_AUDIO`), overlay (`SYSTEM_ALERT_WINDOW`), and foreground service declarations.
- [NovaScreenService.kt](app/src/main/kotlin/com/custom/novahelper/NovaScreenService.kt): Extracts visible UI elements and bounds into JSON and executes taps, label clicks, scrolling, text input, back, and home actions.
- [ApiDispatcher.kt](app/src/main/kotlin/com/custom/novahelper/ApiDispatcher.kt): `HttpURLConnection`-based multi-LLM client supporting **Google Gemini**, **OpenAI (GPT-4o)**, **Anthropic (Claude)**, and **DeepSeek**, with settings stored in `SharedPreferences`.
- [VoiceBridge.kt](app/src/main/kotlin/com/custom/novahelper/VoiceBridge.kt): `SpeechRecognizer` + `TextToSpeech` voice I/O bridge.
- [NovaOverlayService.kt](app/src/main/kotlin/com/custom/novahelper/NovaOverlayService.kt): Draggable floating `Nova` voice trigger running the step-by-step ReAct loop.
- [MainActivity.kt](app/src/main/kotlin/com/custom/novahelper/MainActivity.kt): Jetpack Compose UI for permissions, floating trigger controls, and LLM API settings.
- [.github/workflows/android-build.yml](.github/workflows/android-build.yml): Builds and uploads the downloadable debug APK artifact on every push.

## Build Debug APK

```bash
./gradlew assembleDebug
```
