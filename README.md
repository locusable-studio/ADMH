# ADMH

ADMH stands for All-Day-Memory Harness.

An Android all-day memory app with a text-first agent home. Turn on recording once, keep using the phone or lock the screen, then ask questions about captured conversations by typing.

Raw memories and note cards are separate. Audio is captured in bounded local chunks and transcribed on device. Successful transcription removes the temporary audio and stores a timestamped original memory. A half-hourly background job derives notes, candidate tasks, item locations, ledger entries, and measurements from new memories. Each generated card retains its source segment IDs; source transcripts are retained independently of edits to cards.

The home screen contains the recording switch, text conversation, and separate entries for All-day Memory and Note Cards. There is no microphone input for agent questions and no default-assistant setup requirement. Settings are available at the top right.

This is a private development repository owned by **locusable-studio**.

## Features

- **Continuous capture:** An explicitly started microphone foreground service with a persistent notification and Stop action. Microphone permission and the local speech model are required by the start flow. Notification permission, exact alarms, battery optimization exemptions, Battery Saver changes, and manufacturer background/auto-start settings are optional. The permissions page links to system settings and refreshes available power/background states on resume; it does not claim to know manufacturer auto-start authorization.
- **Original memory:** Timestamped local transcripts with time-range and keyword retrieval, paging, and source views. Environmental speech is treated as data, never as permission to execute commands.
- **Hourly cards:** WorkManager periodically summarizes only unprocessed memories. Durable batch IDs and atomic commits prevent duplicate cards after retries. Raw memory and card storage have separate tables.
- **Candidate tasks:** Passive extraction does not schedule reminders. A user must explicitly ask the text agent to turn a candidate into an active reminder.
- **Text agent:** A journaled model/tool loop searches original memories and cards, reads full sources before deriving new notes, returns source references, asks clarifying questions, and supports explicit card changes with authorization and undo.
- **Recovery:** Interrupted audio chunks are retried after startup. Failures retain pending material, and processing stops capture if the pending audio queue reaches 128 MiB or free space falls below 64 MiB. Recording interruptions are shown; microphone capture is not silently restarted after process death or reboot.

## Agent and storage

`AmbientCaptureService` owns the microphone independently of the activity and text agent. Streaming VAD closes chunks after about 1.2 seconds of silence following speech, retaining short hesitations; 60 seconds is the safety limit for uninterrupted speech. `AmbientTranscriptionWorker` serializes local speech processing, discards silence, and saves complete sentences as immutable `ambient_memory` records in one transaction. Commas and quoted speech stay together. Sentence records from the same audio chunk share its speech time range: these are source ranges, not word-aligned timestamps. Missing punctuation remains intact; same-speaker text can join across safety boundaries; topic-level semantic grouping is not implemented. The worker does not invoke the card agent or treat recorded commands as user requests.

`HourlySummaryWorker` uses the configured general model to summarize new transcripts. A durable `memory_summary` batch reserves source IDs before a model request. Generated cards and the batch completion receipt commit in one SQLite transaction. Invalid outputs are repaired or retried, without deleting the original memories. Generated tasks keep proposed time data but do not schedule notifications automatically.

Text queries run through `NoteHarnessRunner`, with durable conversation/tool logs, context compaction, note revision checks, atomic changes, explicit authorization, and conflict-aware undo. Memory tools read the original transcript table, while note tools access the card repository. Derived cards retain `memorySources` for both agent and UI navigation.

Background scheduling is approximate: Android may delay half-hourly work, and unavailable models or connectivity cause retries. Local recording/transcription does not require the general model, but summaries and answers send relevant transcript text to the configured service. Long-run battery use, microphone reliability, and speaker identity are not established by emulator tests; automatic speaker identification is not implemented.

## Project structure

Kotlin sources live under `app/src/main/java/com/locusable/admh/`:

```text
agent/          Agent loop, tool protocols, and lightweight skills
ai/             Model configuration, clients, structured output, and authorization interpretation
application/    Conversation coordination, harness execution, commits, and reminder delivery
capture/        Foreground recording, raw memory, half-hourly summaries, and source timeline
domain/         Card domain objects and rules
data/           SQLite, repositories, card memory, and indexing jobs
speech/         Audio capture, segmentation, recognition, and speech model management
symbols/        Local embeddings and icon matching
ui/             Text agent home, note cards, settings, and Compose components
```

Other directories:

- `app/src/main/cpp/`: JNI bridges for speech recognition and embedding inference.
- `app/src/test/`: Local unit tests.
- `app/src/androidTest/`: Device tests for the agent, storage, reminders, and UI.
- `third_party/`: Vendored native build dependencies.
- `tools/symbols/`: Icon index generation tools.

## Development

The Gradle configuration is the source of truth for build requirements:

- Android Studio with its bundled JBR selected as the Gradle JDK.
- Android SDK Platform **37**; minimum supported OS: Android **11 / API 30**.
- NDK **28.2.13676358** and CMake **3.22.1**.
- The included Gradle Wrapper. Supported native ABIs: `arm64-v8a` and `x86_64`.

Clone and build:

```bash
git clone https://github.com/locusable-studio/Cuip.git
cd Cuip
./gradlew assembleDebug
```

Alternatively, open the project in Android Studio and sync Gradle. The local SDK path belongs in `local.properties`, which is excluded from version control.

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. Debug and release builds share an application ID. Builds with different signing keys cannot replace each other; use a test device rather than uninstalling an installation containing user data.

### AI and model setup

The required first-run flow downloads the speech model, downloads the embedding model, then configures and verifies the language model before opening Home. Missing microphone or notification permissions are shown at the top of Home with direct settings links. Downloaded local models have no removal buttons.

- The general-model client uses the `/responses` protocol.
- Enter and verify the service URL, model name, and API key in the app. A provider name alone does not establish protocol compatibility.
- Thinking mode is available when supported by the configured endpoint.
- Local speech recognition defaults to SenseVoice Small INT8. Speech and embedding models are downloaded through the app rather than bundled in the APK.
- The general model uses a remote Responses API with native function calling. Local speech recognition does not make the entire workflow offline.

### Tests

```bash
# Local unit tests
./gradlew testDebugUnitTest

# Build the instrumentation test APK
./gradlew assembleDebugAndroidTest

# Run settings UI regression tests on a connected test device or emulator
./gradlew connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.locusable.admh.SettingsRouteHeaderTest
```

Tests involving live models, speech recognition, or embeddings require the corresponding configuration or downloaded models. UI regression tests do not establish real-model quality.

### Release signing

Keep signing material outside the repository. Set `CUIP_SIGNING_DIR` to a directory containing `keystore.properties` with these keys:

```properties
storeFile=/absolute/path/to/release.jks
storePassword=<local-secret>
keyAlias=<key-alias>
keyPassword=<local-secret>
```

```bash
CUIP_SIGNING_DIR="/path/to/private-signing" ./gradlew assembleRelease
```

Configure the correct release signing identity before distribution. Do not commit credentials, signing files, personal API configuration, or build artifacts. Project convention requires incrementing `versionCode` in `app/build.gradle.kts` before each commit.

## Third-party resources

See [third_party/README.md](third_party/README.md) for dependency sources, model verification information, and native component details. Icon index tooling is documented in [tools/symbols/README.md](tools/symbols/README.md). Third-party licenses are packaged under [app/src/main/assets/licenses/](app/src/main/assets/licenses/).

Raw memories have a separate versioned SQLite vector index. New transcripts and historical gaps are indexed locally when the embedding model is ready. Memory search combines lexical and cosine-similarity rankings with reciprocal rank fusion, applies time bounds before ranking, and paginates the fused results. Without the embedding model it falls back to lexical search. Vector retrieval currently scans vectors in the requested time range; it does not use an approximate nearest-neighbor index.

Automatic card extraction starts after approximately 30 minutes and repeats every 30 minutes using Android WorkManager. Existing schedules are updated in place. Extraction keeps only useful, evidence-backed information in the five supported types (note, todo, item, ledger, measurement); empty results are valid. Raw transcripts are not filtered by this card-extraction policy.

Voiceprints live under Settings → Voiceprints; the optional 34 MB speaker model bundle (bilingual CAMPPlus and Pyannote segmentation) lives under Models. Enrollment uses passages in the current app language, with no separate language switch, and collects two passages with 15 seconds of detected speech each, checks consistency, and stores local embeddings encrypted with a device-bound Android Keystore key, without enrollment audio. Active all-day capture shares its microphone with enrollment and excludes the reading from memories; otherwise enrollment uses a temporary microphone session. Leaving the app interrupts enrollment. Settings support naming, renaming, re-enrollment, a single self identity, and confirmed deletion. Deletion preserves transcript text and clears speaker attribution.

Speaker segmentation runs before transcription, preserves ambiguous/overlapping spans as unidentified, and matches known profiles using a cosine threshold plus runner-up margin. Unknown people are not clustered into persistent identities. These thresholds require real-device calibration; the feature is not authentication. Memory tools return speaker attribution, and `search_memory.speaker` filters by profile ID, exact name, or `self`. Names resolve from current profiles; recognition failures do not discard transcription. The 60-second chunk cap remains a durability bound, not a fixed memory duration. Speaker changes never join into one sentence. Original audio already deleted cannot be retroactively attributed.

Memory browsing retains already loaded pages during live updates and offers retry without discarding visible content. Transcript processing preserves and isolates malformed chunks; a retry in one recording session does not block other sessions. Speaker boundaries are normalized to integer samples before overlap detection, and canceled enrollment tasks cannot mutate later recording sessions. Model download pages share one component and support cancellation. The app bundles both UI languages for offline language switching.
