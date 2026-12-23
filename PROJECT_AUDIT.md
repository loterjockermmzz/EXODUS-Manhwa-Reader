# EXODUS Project Audit

Audit date: 2026-12-23
Repository: loterjockermmzz/EXODUS-Manhwa-Reader
Audited ref: master @ 343eb5a0e18423c5925a5cb4858ed45f2d9c690126879ac2e070e41e79eb643c
Working branch: audit/exodus-completion

## Executive summary

EXODUS is an Android screen-reading companion for manga/manhwa apps. Its current implementation captures the device screen with MediaProjection, recognises text using ML Kit, optionally translates recognised text to English on-device, and reads text aloud with Android TextToSpeech.

It is not yet a conventional online manga reader. The current app has no in-app title discovery, chapter catalogue, online page viewer, source/provider integration layer, reading library, bookmarks, or chapter progress system.

Recommendation: preserve the existing screen OCR and TTS capability as a differentiating accessibility/reading-assistance feature, and add the online-reader experience as a separate, modular part of the same app. Do not rewrite the working capture pipeline until it has been revalidated on the Pad 7.

## Repository and project structure

- Private GitHub repository; connected GitHub account has admin/push permissions.
- Default branch: master.
- The audited master branch has one commit: "EXODUS: Initial SHA-256 upload".
- A safe working branch, audit/exodus-completion, was created from the audited master commit. No source files on master were changed.
- Android Gradle project with one app module.
- Main Kotlin files:
  - MainActivity.kt
  - ReaderService.kt
  - ComicTranslator.kt
  - ReaderLanguage.kt
  - ReaderText.kt
  - PendingSpeechTracker.kt
- Unit and instrumentation test source files are present.
- DEVELOPMENT_PROGRESS.md exists, but its last stated update is 2026-12-03.
- No README.md, LICENSE file, or GitHub Actions workflow was present in the audited tree.

## Existing functionality visible in source

1. Compose home screen with Start, Pause, Resume, Replay, and Stop controls.
2. MediaProjection foreground service captures the screen.
3. ML Kit OCR supports Latin, Chinese, Devanagari, Japanese, and Korean recognisers.
4. OCR text ordering and duplicate suppression.
5. Optional on-device language identification and English translation using ML Kit.
6. Android TextToSpeech voice selection and reading-speed setting.
7. Basic status broadcast from the service to the activity.

The progress document records 8 passing unit tests and 5 passing emulator instrumentation tests in its 2026-12-03 session. It also explicitly lists physical-device testing, real-page capture, non-Latin model downloads, translation and audible playback as unverified or blocked. These historical results have not been independently reproduced in this audit.

## Missing product capabilities for the agreed online-first reader

- In-app manga/comic discovery and search.
- Provider/source integration interface and provider catalogue.
- Title details, chapter lists, chapter ordering and pagination.
- Network client, request policy, error handling and rate-limit handling.
- Online chapter image retrieval and a dedicated reading UI.
- Image caching, preloading, memory-aware decoding and retry behaviour.
- Library/favourites, reading history, bookmarks and progress persistence.
- Offline downloads and storage management.
- Provider terms, copyright permission, attribution and account/security review.

The current app dependencies do not show a networking client, database, paging library, or dedicated image-loading library. The manifest includes INTERNET permission, but that alone does not implement online reading.

## Initial technical review items to verify

- Reproduce a clean Gradle build and both test suites before changing application code.
- Confirm Android Gradle Plugin, Gradle wrapper, Kotlin, compileSdk/targetSdk and JDK compatibility in a reproducible environment. Current repository declares AGP 9.5.3, Gradle 9.6.0, Kotlin 2.2.10, compileSdk 37, targetSdk 37 and Gradle daemon JVM 25; compatibility has not been independently verified here.
- Re-test MediaProjection lifecycle and resize behaviour on current Android versions and the Xiaomi Pad 7.
- Test actual manga pages, mixed-language pages and downloaded ML Kit models on a network-connected device.
- Verify translation failure, retry, cancellation and lifecycle handling.
- Review OCR reading-order heuristics against real panel layouts; current code uses geometric line ordering and a fixed horizontal band heuristic for Japanese right-to-left ordering, not panel or speaker understanding.
- Review service state concurrency and resource cleanup under repeated start/pause/resume/stop and projection revocation.
- Confirm package/application ID strategy before any change. Current namespace and applicationId are com.example.exodaus; changing applicationId can affect installation identity and upgrades.

## Recommended staged roadmap

### Stage 0 — Reproducible baseline
- Build the unmodified audited commit in a clean Android environment.
- Run unit tests and instrumentation tests.
- Record exact commands, toolchain versions, output and failures.
- Install the APK on Xiaomi Pad 7 and re-test the existing OCR/TTS flow.

### Stage 1 — Requirements and provider research
- Define supported content providers and their documented access methods.
- Verify provider terms, permission, attribution, rate limits and authentication.
- Separate metadata/discovery APIs from chapter/image delivery.
- Do not scrape or bypass access controls where prohibited.

### Stage 2 — Architecture
- Preserve OCR/TTS as an isolated feature.
- Design provider interfaces, catalogue/search, chapter repository, reader, image pipeline, local persistence, downloads and settings.
- Select dependencies only after comparing requirements and compatibility.

### Stage 3 — Minimal online reader
- Implement one approved provider integration.
- Add title search/details, chapter list and a stable image reader.
- Add caching, retries and reading progress.
- Keep the first implementation narrow and testable.

### Stage 4 — Integration and completion
- Integrate OCR/TTS assistance with the in-app reader where technically appropriate.
- Add more approved providers only after the first integration is stable.
- Add offline downloads, bookmarks and library management.
- Run regression tests and Pad 7 acceptance testing.

## Change-control rules

- Work on audit/exodus-completion, not directly on master.
- Preserve existing functionality unless a measured defect or approved design change requires modification.
- Keep changes small and reviewable.
- Do not copy open-source code without checking its licence and obligations.
- Do not claim a build or device test passed unless it was actually run and its output recorded.
- Do not merge to master without review and explicit approval.
