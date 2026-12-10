# ADMH

[![Android release build](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml/badge.svg)](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml)
![App version](assets/badges/version.svg)
![Android 11 or later](assets/badges/android.svg)

ADMH (All-Day-Memory Harness) is an Android app for finding what was said, decided, or saved in everyday conversations. It turns audio you record into searchable transcripts, conversation topics, daily summaries, and reusable cards.

[**Download the latest APK**](https://github.com/locusable-studio/ADMH/releases/latest)

## Screenshots

Light theme with fictional sample data from a film club’s diner conversation.

<table>
  <tr>
    <td align="center"><img src="assets/screenshots/home.png" width="280" alt="Home chat answering questions about a screening and a projector adapter"><br><strong>Home</strong></td>
    <td align="center"><img src="assets/screenshots/memory-topics.png" width="280" alt="Memory overview with grouped conversation topics and summaries"><br><strong>Memory: Topics</strong></td>
  </tr>
  <tr>
    <td align="center"><img src="assets/screenshots/memory-original.png" width="280" alt="Original memory transcript with timestamps and the recorded user’s speech marked Me"><br><strong>Memory: Original transcript</strong></td>
    <td align="center"><img src="assets/screenshots/recollections.png" width="280" alt="Recollection cards for an expense, a screening, and an item location"><br><strong>Recollections</strong></td>
  </tr>
</table>

## Features

- **Memory** puts timestamped transcripts, conversation topics, and daily summaries in a searchable timeline.
- **Recollections** keep useful details as notes, tasks, item locations, income and expenses, or measurements. Topics and recollections can indicate when a source matches your enrolled voice.
- **Chat** searches transcripts, topics, cards, and earlier chats. It can also manage cards, reminders, vocabulary, topics, and saved preferences. By default, it asks you to approve changes before applying them.

## Install and set up

ADMH requires an ARM64 device running Android 11 or later. Download the APK from the **Assets** section of the latest release and open it. Android may ask you to allow installation from the app that opened the file.

1. Grant microphone access and **All files access**, and allow unrestricted battery use. Setup requires all three.
2. Download the on-device speech recognition, embedding, and speaker recognition models.
3. Configure and verify a model provider that supports the OpenAI Responses API with function calling.

Voice enrollment is optional. Enroll your voice if you want ADMH to mark your speech in transcripts.

After setup, official builds can check GitHub Releases for updates at most once per day when brought to the foreground. You can also check manually in **Settings → About**. ADMH only downloads after you choose to, verifies the APK, and opens Android’s installer so you can confirm.

## Data and privacy

Voice activity detection, transcription, speaker matching, and embedding generation run on your device. Chat and background organization send relevant text to the provider you configure, not microphone audio. Depending on the task, that text can include transcript excerpts, recollections, chat history, or saved preferences. Only record conversations you have permission to record.

The shared `ADMH/` directory holds the SQLite database (`memory/admh.db`), downloaded models (`models/`), and pending or retained recordings (`recordings/`). Files in that directory can remain after uninstalling the app. ADMH keeps provider settings and API credentials separate in app-private storage, encrypted with a key managed by Android Keystore.

## Build from source

Use JDK 17 and install Android SDK Platform 37, Build Tools 36.0.0, NDK 28.2.13676358, and CMake 3.22.1. Open the project in Android Studio or run the Gradle wrapper from the repository root:

```sh
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. To run the Android instrumentation tests, install the debug APK on an ARM64 test device or emulator and grant it **All files access**. With only that device connected, run:

```sh
./gradlew :app:connectedDebugAndroidTest
```

Debug builds use a different signing key from official releases. They cannot overwrite an official installation or use its in-app updater.

## How it works

### Capture and organization

```mermaid
flowchart TD
    Mic["Microphone"] --> VAD["On-device voice activity detection"]
    VAD -->|Speech or split continuation| Audio[("Pending audio chunks")]
    Audio --> ASR["On-device transcription"]
    Audio --> Speaker["On-device speaker matching"]
    ASR --> Raw[("Timestamped transcripts")]
    Speaker -->|Optional speaker labels| Raw

    Raw --> Group
    Raw --> Extract
    Raw -->|Primary evidence| DailyReview

    subgraph Organization["Background workers using the configured provider"]
        Group["Topic grouping"] --> Topics[("Conversation topics")]
        Topics -->|Closed topics and source excerpts| TopicReview["Topic review"]
        TopicReview -->|Titles and summaries| Topics
        Extract["Recollection extraction"] --> Cards[("Recollections")]
        Topics -.->|Optional context| DailyReview["Daily summarization"]
        Cards -.->|Optional context| DailyReview
        DailyReview --> Daily[("Daily summaries")]
    end
```

During all-day capture, quiet audio is buffered in memory. ADMH writes a chunk to disk when it detects speech or needs to continue a split recording. Pending chunks allow interrupted transcription to resume. If you enroll your voice, local speaker matching can also label segments after transcription.

Background workers call the configured provider for topic grouping, closed-topic review, recollection extraction, and daily summarization. Daily summaries use transcript excerpts as their primary evidence; topic and recollection overviews are optional context. SQLite stores transcripts and processing checkpoints so workers can resume without reapplying committed changes.

### Chat and retrieval

```mermaid
flowchart TD
    Home["Home chat"] --> Agent["On-device tool loop"]
    Agent <-->|Model requests and responses| Provider["Configured model provider"]
    Agent -->|Tool calls and results| Journal[("SQLite execution journal")]

    Agent <-->|Read tools and results| Search["Local retrieval"]
    Search --> Keywords["Keyword matching"]
    Search --> Vectors["On-device embeddings and vector matching"]
    Keywords --> Sources[("Transcripts, topics, recollections, and chat history")]
    Vectors --> Sources

    Agent -->|Proposed changes| Policy["Permission checks, validation, and approval"]
    Policy -->|Apply permitted changes| Writes["Cards and reminders, topics, vocabulary, or preferences"]
```

ADMH runs tools and searches local data on the device. Search combines keyword matches with semantic matches when embeddings are available. Topic keywords can match the title, summary, or linked transcripts. The execution journal records tool calls and results separately from the searchable chat history. Model requests can include retrieved excerpts and saved preferences.

In **Danger Zone**, **Allow dangerous operations** enables deletions, bulk overwrites, and dissolving topics, but does not bypass approval. **Fully automatic execution** skips approval for permitted changes, not permission or validation checks. In manual mode, **Continue task** can resume a paused task from its checkpoint after it reaches an execution limit. **End current task** stops pending work without undoing committed changes.

**User Preferences** is an editable field of up to 500 characters on the home screen. It tells ADMH what to prioritize or skip when automatically collecting topics and recollections. You can edit it yourself or explicitly ask the assistant to update your user preferences (also called long-term memory). Changes proposed by the assistant require your approval by default. Saved preferences are not automatically included in ordinary chat requests.

## Contributing

Open an [issue](https://github.com/locusable-studio/ADMH/issues) for bug reports or feature requests. For bugs, include the app version, Android version, and steps to reproduce. Remove recordings, transcripts, credentials, and other private data before attaching logs or screenshots. For code changes, include a short description and how you tested them in your pull request.

## License

Copyright © 2026 Locusable Studio

ADMH is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components are covered by their [respective licenses](third_party/README.md).
