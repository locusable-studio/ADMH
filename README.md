# ADMH

[![Android release build](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml/badge.svg)](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml)
![App version](assets/badges/version.svg)
![Android 11 or later](assets/badges/android.svg)

ADMH (All-Day-Memory Harness) turns conversations into a searchable journal on Android. It transcribes speech on your device. When you connect an AI provider, the assistant organizes conversations into entries, links related entries across days, and answers questions about what you discussed.

[**Download the latest APK**](https://github.com/locusable-studio/ADMH/releases/latest)

## Features

- In **Journal**, choose a date, read the daily summary, expand an entry to see its subtopics, or check off a task. Open **All tasks** to search open and completed tasks across days. The assistant also identifies transactions, item locations, and measurements.
- In **Transcripts**, choose a date to see what was said and when. Filter that day’s transcripts by keyword or follow a link to the corresponding journal entry.
- In **Pages**, follow a person, place, or subject across days. Tap a linked name in the journal to see all the entries on its page.
- In **Chat**, ask a question like “Where did I put the projector adapter?” Expand **Activity** to see what the assistant looked up. You can also ask it to save a new note or correct an entry.

Use **Search** from any tab to find pages, journal entries, transcript excerpts, and chat messages. Open an entry to review its source transcripts, follow a reference back to an earlier discussion, or follow a backlink forward to a later decision.

## Screenshots

Over breakfast, a fictional film club plans a Sunday screening, finds a spare HDMI adapter, and splits the bill. Here’s how the same conversation appears in all four tabs using the light theme.

<table>
  <tr>
    <td align="center"><img src="assets/screenshots/journal.png" width="280" alt="Daily summary, breakfast bill, and Sunday screening plans with a task to notify the club"><br><strong>Journal</strong></td>
    <td align="center"><img src="assets/screenshots/transcripts.png" width="280" alt="Timestamped conversation about the bill and screening time, with the user’s speech marked Me"><br><strong>Transcripts</strong></td>
  </tr>
  <tr>
    <td align="center"><img src="assets/screenshots/pages.png" width="280" alt="Recently linked pages for the film club, Marco, the community hall, and the diner"><br><strong>Pages</strong></td>
    <td align="center"><img src="assets/screenshots/chat.png" width="280" alt="Answers about the screening time, the spare HDMI adapter, and each person’s share of breakfast"><br><strong>Chat</strong></td>
  </tr>
</table>

## Install and set up

ADMH requires an ARM64 device running Android 11 or later. Download the APK from the **Assets** section of the latest release and open it. Android may ask you to allow installation from the app that opened the file.

**Upgrading from the previous memory system?** The journal starts empty. ADMH does not import earlier cards, topics, or chats. Earlier transcripts remain in the original database and do not appear in the new journal.

1. Grant microphone access and **All files access**, and allow unrestricted battery use. Notifications and location are optional. Allowing location during setup turns on location recording. Choose precise location for street and venue matching. You can change permissions later in **Settings → Permissions**.
2. Download the speech recognition model. The local embedding and speaker recognition models are optional.
3. For automatic journal entries, linked pages, and chat, connect a provider that supports the OpenAI Responses API with function calling. For local transcription only, finish setup without connecting a provider. You can connect later in **Settings → Models**.

Tap **Not recording** at the top of any tab to start recording. Tap **Recording** to pause. If you enroll your voice, ADMH labels your speech **Me** in transcripts. Other speakers remain unnamed.

### Changes made through chat

When you explicitly ask the assistant to save a new note, it adds the note directly to your journal. By default, it asks for confirmation before changing existing entries, entities, aliases, or links. **Settings → Chat settings → Danger zone → Auto-apply journal and entity changes** lets the assistant apply those changes immediately, including deletions, merges, splits, bulk edits, and undo. Changes to preferences and vocabulary still require confirmation.

### Updates

Official builds check GitHub Releases for updates when you open the app, at most once a day. You can also check manually in **Settings → About**. If you choose to download an update, ADMH verifies the APK and opens Android’s installer for you to confirm.

## Data and privacy

Only record conversations you have permission to record. Voice activity detection, transcription, speaker matching, and embedding generation run on your device. Microphone audio stays on your device. Chat and background organization send relevant text to your configured provider. Depending on the task, that can include transcript excerpts, journal entries, candidate page names and descriptions, chat history, or saved preferences.

Audio retention is off by default. When enabled, new recordings are kept as 16 kHz mono signed 16-bit little-endian PCM files in `ADMH/recordings/retained/` after transcription. Turning retention off leaves existing files in place.

Recording location is optional and off by default. During speech, ADMH reuses recent system fixes or asks Android's network provider for a single fix at most once every ten minutes during continuous recording. Location lookup runs independently from audio capture and transcription. A nearby place describes the phone's surroundings when speech was recorded. It cannot establish a visit or the location of someone mentioned in a transcript.

Address lookup is offline by default. The app uses selected [GeoNames](https://www.geonames.org/) cities under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), administrative boundaries in the Guangdong region and named streets and places in Shenzhen. The [offline address dataset](app/src/main/assets/nearby-places) is derived from [© OpenStreetMap contributors](https://www.openstreetmap.org/copyright) and distributed under [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Coverage varies. With precise permission, you can separately enable **Online address lookup** under **Recording & transcripts**. When offline coverage is insufficient, Android may then send coordinates to its geocoding provider.

ADMH stores only rounded coordinates and resolved names in encrypted app-private storage excluded from backups. Turn off location recording to disable collection, online lookup and chat access, then choose **Clear recorded locations** to remove history. Chat can filter by district, street and venue on the device. The location tool returns recording times and entry IDs to the configured chat provider. It includes a city name only when the local catalog explicitly identifies it as shareable. Coordinates, other localities and detailed addresses stay out of tool results.

The shared `ADMH/` directory holds the SQLite database (`memory/journal.db`), downloaded models (`models/`), and pending or retained recordings (`recordings/`). Files in that directory can remain after uninstalling the app. ADMH keeps provider settings and API credentials separate in app-private storage, encrypted with a key managed by Android Keystore.

## Build from source

The release workflow launches Gradle with JDK 17. The Gradle daemon uses JDK 25, which Gradle can download automatically. Install Android SDK Platform 37.0, Build Tools 36.0.0, NDK 28.2.13676358, and CMake 3.22.1. Open the project in Android Studio or run the Gradle wrapper from the repository root.

```sh
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. To run the Android instrumentation tests, install the debug APK on an ARM64 test device or emulator and grant it **All files access**. Connect only that device and run the following command.

```sh
./gradlew :app:connectedDebugAndroidTest
```

Debug builds use a different signing key from official releases. They cannot overwrite an official installation or use its in-app updater.

## How it works

### Capture and journal organization

```mermaid
flowchart TD
    subgraph Capture["On-device capture"]
        Mic["Microphone"] -->|Voice activity detection| Audio[("Pending audio chunks")]
        Audio --> ASR["Speech recognition"]
        Audio -.-> Speaker["Optional speaker matching"]
        ASR --> Raw[("Timestamped transcripts")]
        Speaker -.-> Raw
    end

    Raw -->|Eligible transcripts| Queue[("Local processing queue")]
    Queue -->|Batch by date| Organize["AI journal organization"]
    Organize -->|Entries and page links| Journal[("Local SQLite journal")]
    Journal <-->|Related entries| Review["Review and regroup events"]
    Journal -->|Entries before 23:30| Summarize["Save daily summary"]
```

Transcription works offline. ADMH keeps transcripts on the device and skips low-information segments when queuing work for the assistant. With a provider connected, background workers organize each batch into entries and subtopics, review related events, and generate daily summaries.

One SQLite transaction saves the entries, their source references, and their page links, then removes the processed batch from the queue. The journal, linked pages, and search results all open the same underlying entry.

ADMH schedules the daily summary for **23:30 in the device’s time zone**. It uses entries from midnight up to that cutoff and can consult their source transcripts. Pending work or a network outage can delay the summary.

### Chat and retrieval

```mermaid
flowchart TD
    Chat["Chat"] <-->|Prompt and reply| Agent["On-device agent"]
    Agent <-->|Text and tool requests| Provider["Configured model provider"]
    Agent <-->|Tool calls and results| Tools["Local retrieval tools"]
    Tools --> Keywords["Keyword search"]
    Tools -.-> Semantic["Optional semantic search"]
    Keywords --> Records[("Local SQLite records")]
    Semantic --> Vectors[("On-device vector index")]
    Agent -->|Proposed edits| Checks["Validate proposed edits"]
    Checks -->|Confirm if required| Records
```

The on-device agent starts with basic search and reading tools and loads additional tools as needed. For example, to find the projector adapter, it can search journal entries, follow a link to the camera bag page, and check the original transcript. The app sends relevant text to the provider and streams the answer back to Chat.

With semantic search enabled and the embedding model installed, a background worker indexes transcripts, journal entries, and pages on the device. The assistant can then find related passages even when your question uses different words. Chat history remains searchable by keyword.

For requests that change the journal, ADMH validates the proposed changes and applies the [chat confirmation rules](#changes-made-through-chat) before saving them.

After event review, the app uses shared pages and keywords to find candidate entries on the device. The configured model checks whether a later entry directly follows up on an earlier one. Each accepted reference works in both directions. Edits and merges trigger another check. Existing journal entries are processed in batches after upgrade. This uses additional model requests.

## Contributing

For feature proposals, see the [product principles](PRODUCT.md) and the [one-week test](PRODUCT.md#the-one-week-test).

Open an [issue](https://github.com/locusable-studio/ADMH/issues) for bug reports or feature requests. For bugs, include the app version, Android version, and steps to reproduce. Remove recordings, transcripts, credentials, and other private data before attaching logs or screenshots. For code changes, include a short description and how you tested them in your pull request.

## License

Copyright © 2026 Locusable Studio

ADMH is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components are covered by their [respective licenses](third_party/README.md).
