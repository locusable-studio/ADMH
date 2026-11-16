# Note Harness

A voice-first AI notebook for Android, with a persistent agent harness for capturing, finding, organizing, and revising notes through conversation. The assistant presents the conversation; the app manages saved notes.

The system assistant presents one conversation card for voice input, task progress, clarification, authorization, and results. Saved notes live in the app's Notes library, with search, type and color filters, archive, and export. The assistant can open the library or a specific note referenced by a tool result; it does not display a second note collection. Dismissing a harness conversation preserves its progress and pending proposal. Starting a new conversation and cancelling the current task are separate actions, and cancellation preserves committed note changes.

The Notes library opens settings from its top-right button. Appearance, voice input, models, data management, permissions, and About all live inside that settings page; subpages use the top back button and system back navigation.

This is a private development repository owned by **locusable-studio**.

## Features

- **Voice capture:** Transcribe speech locally and use AI to organize it. One recording can produce multiple cards.
- **Typed cards:** Notes, tasks and reminders, item locations, ledger entries, and measurements, each with an appropriate presentation.
- **Persistent conversations:** New voice sessions retain their journal across clarification, interruption, and continuation, without the legacy intake flow's 10-turn limit. Long histories are compacted for model requests and remain available through a history tool.
- **Card operations:** Create, update, complete, archive, and query cards through voice.
- **Card memory:** Combine keyword and vector retrieval over active cards. Archived cards are excluded from memory recall.
- **Note editing and recovery:** Read current revisions, apply atomic batches, retain provenance, and undo change groups when no later edits conflict. Stable operation keys prevent duplicate writes during retries.
- **App-enforced confirmation:** Pause bulk changes to existing notes and archiving of active reminders for fresh authorization. Recheck versions before applying approved changes; starting a new conversation stops outstanding work while preserving committed edits.
- **Android integration:** Default digital assistant support, reminder notifications, and permission setup.
- **Material UI:** Jetpack Compose and Material 3, English and Simplified Chinese, light and dark themes, and system dynamic colors.

## Agent and storage

New voice input runs through `NoteHarnessRunner`: local speech recognition, durable conversation context, note retrieval, native model tool calls, validation, execution, and result feedback. Existing intake records retain their original processing path.

The harness journals model calls before execution and stores each write and its tool receipt in the same SQLite transaction. Notes have identities independent of the voice input that created them. A task can read, write, and revise repeatedly before finishing. Network failures and execution budgets pause the task with its committed progress intact; voice input can interrupt an in-flight response and supply corrections. Cancellation preserves completed changes; explicit undo restores a recorded change group only if its snapshots still match.

Only one model loop runs per session at a time. An empty voice interruption resumes pending calls; a new user turn supersedes unexecuted calls from the older input. Authorization decisions are journaled and recoverable, and an expired confirmation leaves the task available for revision rather than discarding it. Every tool argument is schema-validated before execution. Partial edits require the affected text to have been read at the current revision, and full replacements require complete reading. Context compaction retains whole call/result groups, preserves the beginning and latest correction of oversized user turns, and exposes journal positions for exact recall.

Lightweight skills define tasks and structured outputs. One general model interprets intent, chooses tools, checks their results, and decides whether to continue, clarify, or finish. There is no separate decision model. The app validates fields and authorization, executes changes, persists data, and enforces iteration and cancellation limits. Missing information leads to clarification; unfinished drafts are not immediately saved as cards.

**SQLite** stores cards, conversation turns, and index metadata. New recordings are temporary: audio is deleted after transcription is saved, while failed recordings are retained for retry. Cards have no playback control. Existing audio files remain available in exports. Downloaded models are stored as files. Keyword indexes and pending vectorization jobs are persistent, with vector work handled in the background.

## Project structure

Kotlin sources live under `app/src/main/java/com/locusable/cuip/`:

```text
agent/          Agent loop, tool protocols, and lightweight skills
ai/             Model configuration, clients, structured output, and authorization interpretation
application/    Conversation coordination, intake execution, commits, and reminder delivery
domain/         Card domain objects and rules
data/           SQLite, repositories, card memory, and indexing jobs
speech/         Audio capture, segmentation, recognition, and speech model management
symbols/        Local embeddings and icon matching
ui/             Conversation assistant, note library, settings, and other Compose screens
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

Complete general-model and permission setup in the app:

- The general-model client uses the `/responses` protocol.
- Enter and verify the service URL, model name, and API key in the app. A provider name alone does not establish protocol compatibility.
- DeepSeek and OpenAI have URL shortcuts and a thinking-mode switch when supported by the configured endpoint.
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
  -Pandroid.testInstrumentationRunnerArguments.class=com.locusable.cuip.SettingsRouteHeaderTest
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
