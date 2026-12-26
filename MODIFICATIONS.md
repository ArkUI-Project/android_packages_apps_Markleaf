# Modifications

Upstream: Markleaf v2.79.0 (versionCode 196), from `markleaf-android-main.zip`
(https://github.com/jeiel85/markleaf-android). Licensed under Apache-2.0;
see `LICENSE` and `NOTICE`.

Fork maintained by: ArkUI Project, starting 2026-12-25.

## Rules for every change

- Do not delete or alter upstream copyright / license headers.
- Every modified source file gets a prominent notice near its top, e.g.:

  Kotlin:
  `// Modified by the ArkUI Project on 2026-12-25: <short summary>.`

  XML:
  `<!-- Modified by the ArkUI Project on 2026-12-25: <short summary>. -->`

- Add an entry below for each batch of changes (date, files, reason).
  This satisfies Apache-2.0 §4(b) together with the per-file headers.

## 2026-12-25 — License preparation (no source code changes yet)

- Added root `NOTICE` and this `MODIFICATIONS.md`.
- Added `app/src/main/assets/licenses/`:
  - `Markleaf-Apache-2.0.txt`
  - `README.md`, `heavy/SOURCES.md`
  - `heavy/`: SenseVoiceSmall (FunASR Model License v1.1), pyannote
    segmentation-3.0 (MIT), Silero VAD (MIT), 3D-Speaker CAM++ (Apache-2.0)
  - `runtime/`: sherpa-onnx (Apache-2.0), ONNX Runtime (MIT + third-party
    notices), espeak-ng (GPL-3.0)

## 2026-12-25 — Remove all preset (starter) notes

- Deleted `data/onboarding/StarterNotesSeeder.kt`.
- `MainActivity.kt`: removed seeding call and import (file header updated).
- `widget/SingleNoteWidgetConfigureActivity.kt`: removed seeding call and
  unused coroutine imports (file header updated).
- Deleted `res/raw/starter_notes.md`, `res/raw-*/starter_notes.md`
  (de/es/fr/hr/ja/ko/ru/sk/vi/zh-rTW) and `res/raw/markleaf_sample_cover.png`.
- Deleted tests: `StarterNoteStructureTest.kt`, `StarterNotesSeederTest.kt`,
  `SingleNoteWidgetConfigureActivityTest.kt`; removed
  `ResourceParityTest.localizedStarterNotesExist`.
- Result: a fresh install / cleared app data starts with an empty notes list,
  no sample notes and no sample attachment.

## 2026-12-25 — Default colors follow the system palette

- `AppSettings.kt`: default `colorPalette` changed from `MARKLEAF_GREEN` to
  `MATERIAL_YOU`; `effectiveColorPalette` falls back to `MATERIAL_YOU` when a
  custom theme is selected but missing.
- `AppSettingsRepository.kt`: default/unknown stored palette now
  `MATERIAL_YOU`; removing an in-use custom theme returns to `MATERIAL_YOU`.
- `WidgetPaletteStore.kt`: widget mirror default palette now `MATERIAL_YOU`.
- Updated `CustomThemeCodecTest` and `WidgetPaletteTest` expectations.

## 2026-12-25 — Microphone button in the editor formatting row

- `EditorFormattingControls.kt`: added a fixed microphone button at the right
  edge of the formatting entry row (uses `Icons.Filled.Mic`, label
  `R.string.record_audio`, triggers `EditorFormattingAction.RECORD_AUDIO`) and
  removed the user-row duplicate of that action; middle actions still scroll.
- `EditorScreen.kt`: mount the formatting row when `canRecordAudio` so the
  microphone stays available even if `Aa` is hidden and there is no undo step.

## 2026-12-25 — On-device heavy meeting transcription (version 2.79.1 / 197)

- `app/build.gradle.kts`: versionCode 196→197, versionName 2.79.0→2.79.1;
  added `libs/sherpa-onnx-classes.jar` as a local implementation dependency.
- Added `jniLibs/arm64-v8a/libsherpa-onnx-jni.so` (22.2 MB, sherpa-onnx
  v1.12.x runtime from ArkVoice) and `proguard-rules.pro` keep rule for
  `com.k2fsa.sherpa.onnx.**` (JNI name lookups).
- New package `com.markleaf.notes.meeting`:
  - `ModelLocator.kt`: finds heavy STT models in `/product/etc/arkvoice/heavy`
    → `/system_ext/etc/arkvoice/heavy` → external files dir → internal files dir.
  - `HeavySttEngine.kt`: sherpa-onnx Silero VAD + SenseVoice-Small int8
    (`language=auto`, ITN) + CAM++ `zh_en` speaker embedding extractor.
  - `IncrementalTranscriber.kt`: 512-sample VAD windows, per-utterance
    SenseVoice recognition, CAM++ embedding, speaker assignment.
  - `VoiceGenderEstimator.kt`: autocorrelation F0 median → `女声`/`男声`/`说话人`.
  - `SpeakerRegistry.kt`: online cosine clustering (session ≥0.52), remembered
    voiceprints (`/files/meetings/speaker_profiles.json`, ≥0.58), naming
    `女声 1…`, `男声 1…`, `说话人 1…`.
  - `MeetingCaptureService.kt`: foreground service in `:meeting` process
    (`foregroundServiceType=microphone`), AudioRecord 16 kHz mono PCM16 →
    `files/meetings/<sessionId>/audio.wav`, transcription every 10 s →
    `files/meetings/<sessionId>/transcript.json` (atomic writes), broadcasts
    UPDATE/DONE/ERROR, stop action in the notification. Debug builds also
    accept a WAV file (`testWav` extra / `ui_test_wav.txt` marker) for tests.
  - `MeetingController.kt`: UI-process BroadcastReceiver + state, imports the
    final Markdown into the note, renames speakers in note + sidecar and
    remembers the voiceprint (`SpeakerProfileStore.remember`).
  - `MeetingPanel.kt`: bottom panel with live transcript, elapsed time,
    stop/close, speaker rename dialog (freetext + presets + remember checkbox).
  - `MeetingModels.kt`: sidecar JSON model, atomic write/read, `markdownFrom`
    (`名字：内容` turns separated by blank lines, consecutive same-speaker turns
    merged), elapsed formatting.
- `EditorScreen.kt`: microphone action and quick-insert RECORD now start the
  meeting service instead of the system recorder; permission request
  (RECORD_AUDIO + POST_NOTIFICATIONS); hides keyboard when recording starts and
  after import; appends the final transcript to the note; replaces renamed
  speaker prefixes; mounts `MeetingPanel` as the Scaffold bottom bar; restores
  an active recorder or imports a missed completed transcript when reopening
  the note.
- `AndroidManifest.xml` + `AndroidManifest-sideload.xml`: added RECORD_AUDIO,
  FOREGROUND_SERVICE, FOREGROUND_SERVICE_MICROPHONE, POST_NOTIFICATIONS,
  WAKE_LOCK permissions and the `:meeting` service declaration (same edits in
  both files; no INTERNET added to the main manifest).

## 2026-12-25 — Material 3 Expressive UI + microphone-only transcription (2.79.4 / 200)

- `app/build.gradle.kts`: Material3 / material3-window-size-class 1.3.1 → 1.4.0
  (compatible with the existing Compose BOM; the 1.4 Kotlin Expressive theme API
  is still library-internal, so the expressive look is built from public APIs).
  versionCode 198→200, versionName 2.79.2→2.79.4.
- `ui/theme/Theme.kt`: expressive shape scale (`ExpressiveShapes`: 8/12/16/20/28dp)
  and expressive typography (bold display/headline/title, larger titles, unchanged
  body metrics); applied to `MaterialTheme`.
- `feature/notes/NotesListScreen.kt`: large expressive FAB (96dp, 28dp corners,
  36dp glyph) and `headlineLarge` title.
- `meeting/MeetingPanel.kt`: 28dp rounded top sheet on `surfaceContainerHigh`.
- `ui/component/PressScale.kt`: livelier spring on press/release.
- `meeting/MeetingController.kt` + `meeting/MeetingCaptureService.kt`: removed the
  debug fixed-WAV input (`ui_test_wav.txt` marker / `testWav` extra / `feedTestWav`);
  pressing the editor microphone always records the real microphone and streams
  it into STT.

## 2026-12-25 — Streaming transcript output + bold speaker names (2.79.2 / 198)

- `HeavySttEngine.kt`: loads the optional streaming Zipformer
  (`StreamingRecognizer`) from `heavy/streaming/` or `/product/etc/arkvoice/stt`
  (the model ArkVoice already ships) for a live partial hypothesis.
- `IncrementalTranscriber.kt`: exposes `partial` (live text, reset when a VAD
  utterance closes); `feed()` accepts audio continuously.
- `MeetingCaptureService.kt`: removed the 10-second batching — audio is fed to
  the pipeline in ~100 ms slices, final segments are written/broadcast as soon
  as VAD closes an utterance, and partial text at most every 400 ms. Debug WAV
  input is paced to look live.
- `MeetingModels.kt` / `MeetingController.kt` / `MeetingPanel.kt`: `partial`
  travels in the sidecar JSON and UI state; the panel shows the live partial
  line with a three-dot typing animation in front, reveals the partial text
  character by character at a steady rate (`SmoothStreamingText`) instead of
  jumping every update, scrolls smoothly, and renders the `**speaker**：text`
  Markdown with bold speaker names.
- `MeetingModels.markdownFrom`: speaker label now emitted bold
  (`**中年女声**：内容`); `EditorScreen.kt` rename replaces the bold prefix
  (and rewrites the old plain form once if present).
- `app/build.gradle.kts`: versionCode 197→198, versionName 2.79.1→2.79.2.

## 2026-12-26 — STT quality fixes (2.79.5 / 201)

- `HeavySttEngine.kt`: SenseVoice `language` is fixed to `"zh"` (auto language
  ID added latency and mis-tagged short turns); Silero VAD
  `maxSpeechDuration` 10 s -> 15 s and `minSilenceDuration` 0.35 s -> 0.45 s
  so long sentences are not chopped at pauses; loads the optional pyannote
  segmentation model (`OfflineSpeakerDiarization` + CAM++) and exposes
  `speakerPieces()`.
- `IncrementalTranscriber.kt`: long VAD segments are split at pyannote speaker
  turns (adjacent pieces merged when CAM++ voiceprints say same talker);
  the live `partial` now prefers a throttled SenseVoice re-decode of the whole
  utterance (interval adapts to 4x its own cost) and falls back to the
  streaming Zipformer hypothesis before the first preview.
- `MeetingModels.kt`: `MeetingSegment.corrected` / `originalText` (sidecar JSON).

## 2026-12-26 — LLM transcript correction via ArkAssistant gateway (2.79.6 / 202)

- ArkAssistant (`frameworks/base/packages/ArkAssistant`):
  new `AiGatewayProtocol` (+`protocol/`), new exported `AiGatewayService`
  (signature permission `org.arkui.assistant.permission.AI_GATEWAY`, callers
  verified in onBind/message; `task=transcript_correct` only, prompt built
  server-side, provider's Flash model, DeepSeek `thinking: disabled`),
  `AiClient.complete(..., maxTokens, thinking)` parameters, manifest
  permission + service.
- Markleaf `meeting/AiGatewayProtocol.kt`, `AiGatewayClient.kt` (Messenger
  client, blocks on the corrector thread, 50 s reply timeout),
  `TranscriptCorrector.kt`: serial correction queue — a finished speaker turn
  is corrected when another speaker starts; a turn still running after 30 s
  is cut and corrected, then the tail is re-checked after each request
  completes; the last tail is corrected at stop (bounded 12 s wait).
  Responses are JSON-validated per segment (id match, length ratio, digits
  unchanged, edit-distance cap).
- `MeetingCaptureService.kt`: worker loop ticks the corrector (woken by a
  200 ms wait or the AI thread), applies results, rewrites the sidecar and
  broadcasts; final flush before `STATE_DONE`; corrector released in finally.
- Manifests: `<uses-permission org.arkui.assistant.permission.AI_GATEWAY>` and
  `<queries><package org.arkui.assistant/></queries>` in both variants. No
  INTERNET permission is added to Markleaf.

## 2026-12-26 — Whole-transcript proofread + ArkAI summary star (2.79.7 / 203)

- `TranscriptCorrector.kt`: after stop it first finishes the last turn/cut-off
  tail, then runs one overall proofread over the whole transcript from index 0
  in 1000-char chunks (<=20 segments each), re-correcting every segment and
  keeping the first STT text in `originalText`. `MeetingCaptureService` now
  waits up to 90 s for this pass with session state `proofreading`.
- `MeetingModels.kt` / `MeetingController.kt` / `MeetingPanel.kt`: new
  `STATE_PROOFREADING` shows "AI 整体校对中，请稍候…" in the panel (stop
  button disabled while proofreading).
- `EditorFormattingControls.kt` / `EditorScreen.kt`: an ArkAI sparkle button
  (vector copied from ArkAssistant `ic_assistant.xml` as `drawable/ic_arkai.xml`)
  appears left of the microphone once the note owns a finished meeting
  transcript; tapping it launches `org.arkui.assistant.AssistantSendActivity`
  with the note text followed by "请总结这份录音转写" (long notes keep head,
  tail and the instruction within 16000 chars).
- `ArkAiLauncher.kt`: send-entry launcher; falls back to a toast when the
  installed ArkAssistant has no send activity.
- ArkAssistant: `AiGatewayTrust.kt` (shared caller allow-list),
  `AssistantSendActivity.kt` (checks caller + keyguard + enabled, sends the
  prompt via new `AssistantService.SEND` action with a 16000-char cap),
  `AiGatewayService.kt` prompt now calls out popular English/brand spellings
  and context-dependent characters (的/地/得, 在/再, 做/作 ...).

## 2026-12-26 — VAD recall + self-managed buffer + online speaker cut (2.79.8 / 204)

- `IncrementalTranscriber.kt` rewritten around a raw-audio ring buffer:
  - software AGC (gain 1..8, instant attack / slow release, -18 dBFS target, skipped below
    ~-66 dBFS) is applied to the Silero VAD input copy only; ASR, embeddings and pyannote
    always read the original samples.
  - VAD only supplies cut offsets (`seg.start` absolute sample index); the transcriber
    slices its own raw buffer, so overlapping cuts never duplicate or drop audio.
  - energy fallback when the VAD misses speech completely: accumulated raw energy above
    -60 dBFS for >= 1.2 s plus 0.8 s silence finalises the utterance (`leak-end`), and
    8 s of missed continuous speech forces a cut (`leak-cap`).
  - live preview is speech-gated (only shown while speech is present / within 0.8 s of
    it; cleared on silence) and the streaming Zipformer hypothesis is reset over silence.
  - online CAM++ speaker-change probe every 0.6 s over the last 1.5 s while speaking;
    a change is confirmed by two consecutive probes < 0.45 vs the turn centroid and
    >= 0.60 with each other, cutting 0.75 s before the first odd probe (`speaker-change`);
    pyannote still fine-splits the finalised piece.
  - diagnostic logs: `final[reason] start-end dur rms segs`, per-piece speaker/char count,
    and a ~1.6 s `level rms/gain/vad/raw/speech/silence/utt` line.
- `HeavySttEngine.kt`: Silero VAD threshold 0.5 -> 0.35, minSpeechDuration 0.25 -> 0.15 s.

## 2026-12-26 — Remove diarisation (native crash) + fixed 讲述人 + LLM paragraph merge + watchdogs (2.79.9 / 205)

- Crash found in tombstone: `OfflineSpeakerDiarization.process` (pyannote) SIGSEGV inside
  `libsherpa-onnx-jni.so`, killing the `:meeting` process during recording. Speaker
  diarisation/embeddings are now disabled completely:
  - `HeavySttEngine.kt`: pyannote diarizer and CAM++ extractor are no longer loaded.
  - `IncrementalTranscriber.kt`: no pyannote turn splitting, no CAM++ embedding, no online
    speaker-change probes; every finalized utterance is one `讲述人` segment.
- `MeetingModels.kt`: all segments use `SPEAKER_KEY = "host"` / `SPEAKER_LABEL = "讲述人"`;
  `markdownFrom` emits `讲述人：内容` paragraphs (one per segment until the final merge).
- Final LLM merge pass: after stop, `TranscriptCorrector` finishes the tail, proofreads the
  whole transcript, then sends 3500-char chunks with `mode=merge` to the gateway and asks
  the model to fix typos/English/语境字 and merge fragmented utterances into coherent
  paragraphs by context (`{"paragraphs":["..."]}`). Validated (length ratio 0.6–1.25, all
  digits unchanged) before replacing the segment list; on failure the segmented text stays.
  ArkAssistant `AiGatewayService` implements the merge mode with its own system prompt.
- Watchdogs / resources:
  - `MeetingCaptureService`: worker heartbeat + `meeting-watchdog` thread (warn with stack
    trace after 15 s, abort session + broadcast error + kill/restart after 40 s); session
    heartbeat write/broadcast every 2 s so a quiet room is not mistaken for a dead service;
    worker and recorder run at audio priorities; ONNX threads scale to 2–4 by CPU count.
  - `MeetingController`: while recording, the UI polls the sidecar every 3 s and leaves the
    recording state (error "录音服务无响应，已停止") if no heartbeat for 15 s.
  - Proofread wait raised to 150 s and keeps the heartbeat fresh.
- ArkAssistant rebuilt without WSL: sources compiled with WSL's kotlinc 2.2.0 + compose
  compiler plugin against Soong intermediates, merged over the old withres classes jar
  (keeping R), d8-dexed, manifest binary patched (AI_GATEWAY permission, AiGatewayService,
  AssistantSendActivity, version 37/17), platform-signed → installed as update.

## 2026-12-26 — ArkAI-off basic mode + rename to Ark笔记 (2.79.10 / 206)

- `meeting/ArkAiGate.kt`: reads ArkAssistant's master switch (`Settings.Secure`
  `arkui_assistant_enabled`, the same key as ArkAssistant `ConfigStore.enabled`; no
  permission needed and no IPC); `rememberArkAiEnabled()` observes the key on the
  main thread so toggling it in ArkAssistant settings changes the editor live.
- With the switch off the note app is plain notes again:
  - `EditorScreen`: `canRecordAudio = RecordAudioContract.isAvailable && arkAiEnabled`
    hides the microphone button, the `/` record command, the format-panel record item
    and row actions; the ArkAI star is hidden; `startMeetingRecording` and
    `summarizeWithArkAi` refuse with a toast; the meeting panel is not composed; an open
    panel/recording is dismissed when the switch turns off.
  - `MeetingController.rememberMeetingController(noteId, enabled)`: no panel restore /
    pending-transcript import while off.
  - `MeetingCaptureService`: refuses ACTION_START when off (broadcasts an error and
    stops), aborts a running session on the next worker loop (records an error, skips
    the LLM proofread/merge), so no on-device STT runs at all.
- ArkAssistant `AiGatewayService`: rejects every gateway request with "ArkAI 已关闭"
  while `ConfigStore.enabled` is false (rebuilt with the WSL kotlinc output, device base
  APK + new dex, platform-signed, installed as versionCode 37).
- Renamed the app to Ark笔记: `app_name` in all 12 locales; English default prose uses
  "Ark Notes", Chinese (zh / zh-rTW) prose uses "Ark笔记"; technical identifiers
  (`markleafTheme`, `markleaf_green`, sync path examples, package `com.markleaf.notes`,
  backup format marker) unchanged.

## 2026-12-26 — Privacy & licence compliance pass (2.79.11 / 207)

- Privacy dashboard (`PrivacyDashboardScreen.kt`, `values/strings.xml`,
  `values-zh/strings.xml`): rewrote 7 outdated privacy statements (local-first,
  data storage, cloud, no-internet, local-only, app info, local_first) and added
  five sections — microphone & recordings, on-device speech recognition, optional
  ArkAI text processing, behaviour when ArkAI is off, retention & deletion.
- Third-party licence browser: new `feature/settings/ThirdPartyLicensesDialog.kt`
  (full-screen dialog listing and reading `assets/licenses/**`), opened from
  Settings → About → Open source → "Third-party licenses" button in
  `OpenSourceSettings.kt`; shows the SenseVoiceSmall attribution card at the top
  as required by FunASR Model License v1.1.
- Licence files: added `heavy/Streaming-Zipformer-NOTICE.txt`,
  `runtime/espeak-ng-SOURCE-OFFER.md` (GPL-3.0 source/build info + written offer),
  `dependencies/THIRD-PARTY-DEPENDENCIES.md` and
  `dependencies/CommonMark-BSD-2-Clause.txt`; removed pyannote/CAM++ licence
  files and their model files (`models/heavy/` now only SenseVoice, Silero VAD,
  tokens, SHA256SUMS) since diarisation/embeddings are disabled; rewrote
  `licenses/README.md` and `heavy/SOURCES.md`.
- Firmware `packages/apps/Markleaf/Android.bp`: the app import and heavy STT
  modules now reference the license modules (BSD-2-Clause added for CommonMark),
  licence file lists updated, pyannote/CAM++ removed from model and licence
  srcs. ArkVoice already binds its STT/TTS/phonemizer model licences in
  `models/Android.bp` (no change needed there).

## Planned (not started)

- In-app “Open source licenses” screen reading assets/licenses.
- Audio attachment insertion / cleanup / backup exclusion for `meetings/`.

