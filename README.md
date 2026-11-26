# ADMH

ADMH (All-Day-Memory Harness) is an Android app that turns everyday conversations into searchable transcripts, topics, daily summaries, and reusable cards. Ask the assistant what was said, what was decided, or where a detail was saved.

- **Memory** shows timestamped transcripts, conversation topics, and daily summaries.
- **Recall** keeps reusable information in cards for notes, tasks, item locations, income and expenses, and measurements.
- **Chat** looks up past information in transcripts, topics, cards, and earlier chats. Enable **Allow changes for this message** when asking it to manage cards, reminders, vocabulary, topics, or saved preferences.

## Architecture

### Capture and organization

```mermaid
flowchart TD
    Mic[Microphone] --> VAD[Local voice activity detection]
    VAD --> Audio[(Pending audio on device)]
    Audio --> ASR[Local transcription and time alignment]
    Audio --> Speaker[Optional local speaker matching]
    ASR --> Raw[(Timestamped transcripts)]
    Speaker -->|Align or backfill labels| Raw

    Raw --> Queue[Persistent topic grouping queue]
    Queue --> Topics[(Conversation topics)]
    Topics -->|When closed| TopicSummary[Topic review and summary]
    TopicSummary -->|Save title and summary| Topics
    Raw --> Extract[Card extraction worker]
    Extract --> Cards[(Recall cards)]
    Topics -->|Day overview| Review[Daily summary worker]
    Cards -->|Day overview| Review
    Raw -->|Source transcripts| Review
    Review --> Daily[(Daily summaries)]
```

Recorded audio is queued before transcription so interrupted work can resume. Optional speaker matching compares speech with the device owner's enrolled voiceprint and aligns the result with transcript sentences. Separate workers group continuous discussions, review closed topics, extract cards, and write daily summaries from the recorded sources.

### Chat and retrieval

```mermaid
flowchart LR
    Home[Home chat] --> Agent[Agent tool loop]
    Preferences[(User Preferences)] -->|Request context| Agent
    Agent -->|Read or update preferences| Preferences
    Agent -->|All-day memory| Memory[Search transcripts and topics]
    Agent -->|Saved cards| Recall[Search cards]
    Agent -->|Earlier chats| Chat[Search chat history]

    Memory -->|Keywords and vectors| Transcripts[(Transcripts and transcript index)]
    Memory -->|Keywords in titles, summaries and transcripts| Topics[(Memory topics)]
    Topics -->|Embed topic text on device| TopicIndex[(Topic vector index)]
    Memory -->|Semantic matches| TopicIndex
    Recall -->|Keywords and vectors| Cards[(Cards and card index)]
    Chat -->|Keywords and vectors| History[(Chat events and chat index)]
    Agent -->|Apply or undo changes| Write[Validate and commit]
    Write --> Cards
```

Chat selects tools for the requested source. Search combines keyword matches with on-device embeddings, and tools can open matching records for more detail. Background jobs record progress and commit receipts in SQLite to support recovery after a restart.

Home chat is read-only by default. **Allow changes for this message** exposes write tools only for the current task and its validated clarification replies. The executor checks the same scope before running a tool, including when work resumes. Operation confirmation is a separate check: full access can skip confirmation cards, but cannot turn a read-only message into a write task. This separation follows [DeepSeek Harness’s tool admission and execution model](https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/subsystems/tools.md); ADMH keeps its own Android runtime and provider configuration.

Home chat runs up to eight tool-capable model rounds before pausing at a saved checkpoint. For read-only tasks it tries to show the results verified so far. **Continue task** grants another budget for the same task, without changing its scope or repeating committed work. **End current task** is also available while a clarification is pending; it discards pending calls, not changes that have already been committed. Search returns paginated candidates. On context overflow, eligible read results can be shortened for the model without changing the original journal or the user’s message.

**User Preferences** is an editable text field of up to 500 characters for instructions such as “Give the conclusion first, then the details.” Edit it directly, or enable changes and explicitly ask the assistant to remember a preference. The app appends the saved text after the conversation history in chat requests.

## Setup

On Android, use an ARM64 device running Android 11 or later. During onboarding, grant the requested permissions, download the speech and embedding models, and configure a provider that supports the OpenAI Responses API with function calling. To identify your speech in transcripts, enable speaker recognition and enroll your voice.

## Data and privacy

Audio transcription, speaker recognition, and embedding generation run on the device. Chat and background skills send the text they need to the configured model provider. Depending on the task, that can include transcript excerpts, cards, chat history, or user preferences.

On Android, the shared `ADMH/` directory holds the SQLite database (`memory/admh.db`), downloaded models (`models/`), and pending or retained recordings (`recordings/`). API credentials are encrypted with Android Keystore and stored privately.

## Build

Open the repository root in Android Studio. Install Android SDK 37, NDK 28.2.13676358, and CMake 3.22.1. From the repository root, run:

```sh
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## License

ADMH is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components are covered by their [respective licenses](third_party/README.md).
