# Exodus development progress

Updated: 2026-12-03

## Current first-version implementation

- Preserved the Stage 1 MediaProjection foreground service, explicit permission flow, playback controls, speed preference and system voice selection.
- Added Latin, Chinese, Devanagari, Japanese and Korean OCR recognizer routes. Latin is bundled for offline/basic use; other script models use on-demand Google Play services delivery. Auto mode tries Latin, then the other recognizers only when Latin returns no text. A selected language uses its recognizer directly.
- Added top-to-bottom/left-to-right ordering and a conservative Japanese right-to-left column heuristic. Text regions are preserved; bubble identity and panel boundaries are not inferred.
- Added optional on-device language identification and English translation. The user must enable translation; model downloads are Wi-Fi-only. A translation failure is reported and recognized source text is spoken instead.
- Added a 24-by-24 sampled frame fingerprint and 15-second retry backoff for empty or unavailable OCR results, alongside the existing bounded text deduplicator.
- Moved service OCR/translation setup off the main thread. TTS voice enumeration is lazy and runs off the main thread.
- Added language and translation settings and clearer on-device/model download disclosures.
- Configured ABI-specific APK outputs to avoid packaging four copies of the native translation runtime into one universal APK. All four ABIs are still built.

## Verified in this session

- Unit tests: 8 passed, 0 failed.
- Emulator instrumentation: logcat reported 5 tests passed, 0 failed. This included the synthetic three-panel OCR fixture, OCR-to-TTS utterance completion, TTS start/done and immediate TTS interruption.
- The final x86_64 APK installed and the app launched on emulator-5554.
- Start displayed the Android notification permission prompt, then the full-screen MediaProjection prompt. After permission was granted, the service reported OCR ready and remained active.
- Pause and Resume updated the visible status. Replay queued the last recognized text. Stop changed status to Stopped and ActivityManager no longer listed the reader service.
- The earlier cold launch produced an input-dispatch ANR while Chrome/Exodus emulator performance was under heavy load. After deferring TTS voice enumeration and OCR engine setup, a fresh launch and Start-to-permission flow completed without another ANR in the observed run.
- Final debug APK outputs were built: x86_64 46,134,611 bytes; arm64-v8a 44,267,599 bytes; armeabi-v7a 34,824,043 bytes; x86 45,988,211 bytes.

## Unverified or blocked

- Chrome did not display the existing fixture: its first-run flow led to a search page, and direct file URL launch was not resolved. The fixture was tested via the instrumentation bitmap, not through screen capture from Chrome.
- A local host server was rejected by automatic review because binding it to all interfaces while exposing the project directory could disclose source files. No workaround was attempted.
- The emulator had no network connection and logcat showed optional OCR modules waiting for download. Korean/Japanese/Chinese/Hindi OCR on downloaded script models is not verified on this emulator. Non-Latin OCR requires compatible Google Play services and model download.
- Translation was not tested because the emulator had no network; Wi-Fi model download is required before first use.
- Emulator TTS accepted and completed OCR-derived text, but physical audibility cannot be established from instrumentation. Audible dialogue through the screen-capture service remains unverified because the fixture could not be displayed in Chrome.
- No visual model distinguishes dialogue, narration and thoughts, identifies speakers/characters, or derives emotion. The implementation deliberately does not guess these.
- Real Android phones and Xiaomi Pad 7 remain untested.

## Remaining work

1. Test the final APK with a real manhwa page on a network-connected device that has Google Play services, then verify at least one downloaded non-Latin OCR model and on-device translation.
2. Test actual captured dialogue through TTS and verify audible Stop behavior on a physical device.
3. Add conservative manual speaker/narrator tracks only after Stage 1 real-page behavior is accepted; automatic character identity and emotional delivery require a suitable vision/story model and are not implemented.
