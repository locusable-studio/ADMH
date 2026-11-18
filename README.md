# ADMH

ADMH (All-Day-Memory Harness) is an Android app that transcribes conversations, groups related exchanges into topics, and writes a daily summary. It also extracts cards for notes, tasks, item locations, expenses and income, and measurements.

## Architecture

```mermaid
flowchart TD
    Mic[Microphone] --> VAD[Voice activity detection]
    VAD --> Audio[Queued audio segments]
    Audio --> ASR[On-device transcription and alignment]
    ASR --> Raw[(Timestamped transcripts)]
    Audio --> Speaker[Optional speaker matching]
    Speaker --> Raw

    Raw --> Queue[Persistent work queue]
    Queue --> Topics[Conversation topics]
    Queue --> Cards[Structured cards]
    Topics --> Daily[Daily summary]
    Cards --> Daily

    Raw --> Index[Transcript, card and chat vector indexes]
    Topics -->|Embed title and summary| TopicIndex[(Topic vector index)]
    Cards --> Index
    History[(Chat history)] --> Index
    Home[Home chat] --> Agent[Agent tool loop]
    Agent --> Search[Scoped search tools]
    Search --> Raw
    Search --> TopicSearch[Hybrid topic search]
    TopicSearch -->|Keyword matches| Topics
    TopicSearch -->|Semantic matches| TopicIndex
    Search --> Cards
    Search --> History
    Search --> Index
    Agent --> Changes[Validated card changes]
    Changes --> Cards
```

**Capture and organization.** The app saves audio segments before transcription so interrupted work can resume. A topic follows a continuous discussion or event. Once it ends, the agent writes its title and summary. For each completed day, the daily summary skill reviews the day's cards and topics together, then checks details against the source material.

**Agent execution.** Chat and background tasks share a tool loop. Skills provide task instructions, and tools read sources, validate changes, and save results. SQLite records task progress and commit receipts so workers can resume after a restart. Topic grouping has its own worker, allowing new conversations to be organized while an earlier daily summary is still running.

**Retrieval.** Asking about all-day memories searches transcripts and topics. Asking about saved cards searches across all five card types. Chat history has its own search tool for questions about earlier exchanges with the assistant. Transcript, card, and chat searches combine keyword and vector matches; topic search combines title and summary embeddings with keyword matches in titles, summaries, and source transcripts.

## Setup

Use an ARM64 device running Android 11 or later. During onboarding, grant the required permissions, download the speech and embedding models, and configure a provider that supports the OpenAI Responses API with function calling.

## Data and privacy

Transcription, speaker recognition, and embeddings run on the device. Chat and background skills send relevant text to your configured model provider.

The shared `ADMH/` directory holds the memory database (`memory/admh.db`), downloaded models (`models/`), and pending audio (`recordings/`). API credentials are stored privately and encrypted with Android Keystore.

## Build

Install Android SDK 37, NDK 28.2.13676358, and CMake 3.22.1. From the repository root, run:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## License

ADMH is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components are covered by their [respective licenses](third_party/README.md).
