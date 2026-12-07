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
- **Recall** keeps useful details as notes, tasks, item locations, income and expenses, or measurements. Topics and recall cards can indicate when a source matches your enrolled voice.
- **Chat** searches transcripts, topics, cards, and earlier chats. It can also manage cards, reminders, vocabulary, topics, and saved preferences. By default, it asks you to approve changes before applying them.

## Install and set up

ADMH requires an ARM64 device running Android 11 or later. Download the APK from the **Assets** section of the latest release and open it. Android may ask you to allow installation from the app that opened the file.

1. Grant microphone and shared storage access. If you want continuous capture, follow the setup prompt to allow unrestricted battery use.
2. Download the on-device models during setup.
3. Configure a model provider that supports the OpenAI Responses API with function calling. Enroll your voice if you want ADMH to identify your speech in transcripts.

Once setup is complete, ADMH checks for updates at most once per day when brought to the foreground. You can also check manually in **Settings → About**. ADMH only downloads after you choose to, verifies the APK, and opens Android’s installer so you can confirm. The updater requires an official ADMH build and public access to GitHub Releases.

## Data and privacy

Transcription, speaker matching, and embedding generation run on your device. Chat and background organization send the text needed for the task to the provider you configure. This can include transcript excerpts, cards, chat history, or saved preferences. Only record conversations you have permission to record.

The shared `ADMH/` directory contains the SQLite database (`memory/admh.db`), downloaded models (`models/`), and pending or retained recordings (`recordings/`). Files in this directory can remain after uninstalling the app. API credentials are encrypted with Android Keystore and stored privately.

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

Recorded audio is queued before transcription so interrupted work can resume. Optional speaker matching aligns speech with the enrolled voiceprint. Separate workers group continuous discussions, review closed topics, extract cards, and build daily summaries from the recorded sources.

### Chat and retrieval

```mermaid
flowchart LR
    Home[Home chat] --> Agent[Agent tool loop]
    Preferences[(User preferences)] -->|Request context| Agent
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

Search combines keyword matches with on-device embeddings. Background jobs store progress and commit receipts in SQLite so work can resume without reapplying committed changes.

In **Danger Zone**, **Allow dangerous operations** enables deletions, bulk overwrites, and dissolving topics, but does not bypass approval. **Fully automatic execution** skips approval for permitted changes, not permission checks. When a task reaches its execution limit, **Continue task** can resume from a checkpoint in manual mode; **End current task** stops pending work without undoing changes already made.

**User Preferences** is an editable field of up to 500 characters. You can edit it yourself or ask the assistant to remember a preference and review the proposed change. ADMH adds the saved preferences to chat requests.

## Contributing

Open an [issue](https://github.com/locusable-studio/ADMH/issues) for bug reports or feature requests. For bugs, include the app version, Android version, and steps to reproduce. Remove recordings, transcripts, credentials, and other private data before attaching logs or screenshots. For code changes, include a short description and how you tested them in your pull request.

## Releasing

1. Increase `versionCode`, set `versionName`, and update the [version badge](assets/badges/version.svg).
2. Add non-empty release notes at `.github/release-notes/vX.Y.Z.md` and commit the release changes.
3. Push a matching `vX.Y.Z` tag on the commit to release. The [release workflow](.github/workflows/android-release.yml) builds exactly that commit, regardless of branch, then verifies the signature and publishes the APK and `update.json` with the versioned notes.

Configure the GitHub Actions secrets `ADMH_RELEASE_KEYSTORE` (the existing keystore file, base64-encoded), `ADMH_RELEASE_STORE_PASSWORD`, `ADMH_RELEASE_KEY_ALIAS`, and `ADMH_RELEASE_KEY_PASSWORD`. Keep the same signing key so existing installations can upgrade without uninstalling.

Protect `v*` tags against modification or deletion where GitHub repository rules are available. Do not move a pushed tag or create the release manually. If a run failed after creating a draft, resolve the error and remove only that unpublished draft before rerunning the failed job.

## License

ADMH is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components are covered by their [respective licenses](third_party/README.md).
