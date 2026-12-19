# Nimdroid

An open-source Android voice agent prototype, powered by NVIDIA NIM.
You speak. The app looks at the screen, chooses one small action, and does it with
Android Accessibility. The reply is spoken.

This is a prototype, not a product. It is inspired by
[Joyride](https://github.com/fundotinc/joyride) (MIT), but contains no Joyride code
and no 3D avatar.

- Kotlin, Jetpack Compose, `minSdk 33`, `targetSdk 35`
- Screen capture: MediaProjection, one JPEG per turn, kept in memory only
- Actions: AccessibilityService gestures, `ACTION_SET_TEXT`, global actions
- Voice in: Whisper large-v3 on NVIDIA Cloud Functions (gRPC)
- Eyes and brain: `nvidia/nemotron-nano-12b-v2-vl` on `integrate.api.nvidia.com`
- Voice out: Android TextToSpeech (Arabic, English, French)
- Optional 3D mascot in the overlay: OpenGL ES 3.0, procedural geometry, GLSL
- No backend. No account. The key stays on the phone.

## Install

1. Open the latest build:
   - Release APK: https://github.com/Moddy-Night/nimdroid/releases/latest
   - Or GitHub Actions > "Build debug APK" > artifact `nimdroid-debug`
2. On the phone, allow "install unknown apps" for the browser or file manager.
3. Install the APK. It is a debug build and is not signed for the Play Store.
4. Open Nimdroid and read the onboarding.

## First setup

1. Make a free NVIDIA API key at https://build.nvidia.com (avatar menu > API Keys).
   The key starts with `nvapi-`.
2. In Nimdroid, open **Settings** and paste the key. It is stored with
   EncryptedSharedPreferences and the Android Keystore.
3. Tap **Microphone > Grant**.
4. Tap **Accessibility > Open**, then turn on **Nimdroid Control**.
5. Optional: open battery settings and allow Nimdroid to run without battery limits.
6. Tap **START**. Android asks for screen sharing. Allow it.
   The app moves to the background and a small status pill appears at the top.

Say a short command, for example: "Open the clock" or "Scroll down" or
"Write hello in the search box". Wait for the spoken reply before the next command.

## The agent loop

```
mic 16 kHz -> energy gate -> 1 to 8 s utterance
  -> Whisper large-v3 (gRPC, NVCF function) -> text
  -> newest screen JPEG + UI tree summary + last 3 turns
  -> nemotron-nano-12b-v2-vl -> one JSON action
  -> AccessibilityService -> tap / swipe / scroll / type / back / home / wait
  -> Android TextToSpeech -> spoken answer
```

The model must return exactly one action:

```json
{"action":"tap","x":512,"y":780,"say":"Opening settings"}
```

Coordinates are normalized `0..1000` on both axes, so the model does not need the
screen resolution. The app scales them to real pixels.

A typical turn takes 4 to 7 seconds. Most of the time is network latency and the
vision model.

## The 3D character

The floating overlay can show a small cartoon mascot above the status pill:

- **Listening**: head turns slowly, the glow ring pulses, eyes are green.
- **Thinking**: head tilts, eyes look up, colour turns amber.
- **Acting**: short nod, violet glow.
- **Speaking**: mouth opens with the voice, small nods, cyan glow.

It is drawn with OpenGL ES 3.0 and GLSL shaders. All shapes are made in code
(spheres and a ring); there are no model files and no textures. It runs at about
30 frames per second and stops when the session stops.

Settings has a **3D character** switch. It is on by default. Turn it off to use
only the text pill. The character is also skipped when the phone does not report
OpenGL ES 3.0, or when the first frame does not appear in 2.5 seconds.

## NVIDIA endpoints used

| Job | Service | Notes |
| --- | --- | --- |
| Speech to text | `grpc.nvcf.nvidia.com:443`, Whisper large-v3 | `function-id` header + bearer key. Arabic is supported. |
| Vision and action | `https://integrate.api.nvidia.com/v1/chat/completions` | OpenAI-compatible. Image sent as a base64 JPEG data URI. |
| Speech out | Android TextToSpeech | Offline. No NVIDIA TTS in this version. |

Important details, checked in the NVIDIA docs in December 2026:

- `integrate.api.nvidia.com/v1` does **not** host `/v1/audio/transcriptions`.
  Speech models use NVIDIA Cloud Functions over gRPC.
- Parakeet TDT 0.6b v3 supports 25 European languages and **not Arabic**.
- Nemotron ASR Streaming (`type=multi`) supports Arabic, but it is streaming-only.
- Whisper large-v3 supports Arabic and has an offline call, so it is the default here.
- The ASR function ID is a setting, not a constant. If NVIDIA changes it, paste the
  new ID from the model page on build.nvidia.com.
- The hosted free tier allows about 40 requests per minute. One turn uses two
  requests, so stay under about 20 commands per minute.

## Safety

- A session ends after **10 minutes** or **30 actions**, and when the screen turns off.
- **Stop** in the pill, in the notification, or in the app ends capture at once.
- Risky words (delete, pay, send, call, and Arabic equivalents) ask for a spoken
  "yes" before the action runs.
- One action per model reply. No long blind chains.
- The API key goes only to `integrate.api.nvidia.com` and `nvcf.nvidia.com`.
- Screenshots and audio are not written to disk. Logs do not contain the key.
- `allowBackup=false`, so the key is not copied to cloud backup.
- All traffic uses TLS. Cleartext HTTP is blocked.

## Limits you should know

- Secure windows (banking apps, DRM video) show as black. The app cannot read them.
- Some apps block Accessibility. The app then reports "Failed".
- The energy voice gate is simple. A noisy room causes false starts.
- Arabic accuracy depends on dialect. Modern Standard Arabic works best.
- The vision model can misread a screen and tap the wrong place. Keep the phone
  where you can stop it.
- A debug APK is not hardened. Use a key with a low limit if you share the phone.
- No wake word. Listening starts only when a session starts.

## Build from source

You need JDK 17 and the Android SDK (platform 35, build tools 35). The Gradle wrapper
is not committed; use Gradle 8.9 or open the folder in Android Studio.

```bash
gradle :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

CI does the same on every push to `main` and publishes the APK as a Release tagged
`debug-latest`.

## Project layout

```
app/src/main/java/com/nimdroid/
  MainActivity.kt              Compose UI: onboarding, session, settings
  service/AgentService.kt      Foreground service and agent loop
  access/NimAccessibilityService.kt  Gestures, UI tree, status pill
  capture/ScreenCapture.kt     MediaProjection to JPEG
  audio/AudioCapture.kt        Mic and voice gate
  nvidia/RivaAsrClient.kt      Whisper gRPC
  nvidia/NimChatClient.kt      Vision model and JSON action
  speak/Speaker.kt             Android TTS
  overlay/CharacterView.kt     3D mascot (OpenGL ES 3.0, GLSL)
  data/SettingsStore.kt        Encrypted settings
  agent/                       Action model and shared state
app/src/main/proto/            Reduced Riva ASR protocol (MIT)
```

## Licence

MIT. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
Not affiliated with NVIDIA, OpenAI or fun.inc.
