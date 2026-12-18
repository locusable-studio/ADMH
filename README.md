# ADMH

[![Android release build](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml/badge.svg)](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml)
![App version](assets/badges/version.svg)
![Android 11 or later](assets/badges/android.svg)

ADMH (All-Day-Memory Harness) is a personal memory app for Android. AI organizes recorded conversations, connects related events across days, and uses those connections to answer questions. You can review what happened and trace it back to the transcript without writing notes or maintaining links.

[Product principles (中文)](PRODUCT.md)

[**Download the latest APK**](https://github.com/locusable-studio/ADMH/releases/latest)

## Features

- **Journal** opens on today. Choose another date, expand entries or review the original transcript. Mark a task complete with its checkbox. AI identifies tasks, transactions, item locations and measurements. From an entry, follow a reference back to an earlier discussion or a backlink forward to a decision or outcome.
- **Pages** collect references to the same entry across days. The assistant creates pages for recurring subjects named in the source and links related entries automatically.
- **Chat** searches journal entries, page links and transcripts. Explicit requests to add a note are saved directly. By default, you confirm changes to existing entries, entities, aliases and links. Enable **Auto-apply journal and entity changes** in chat settings to skip confirmation for these changes, including deletions, merges and undo. Changes to preferences and vocabulary still require confirmation.
- **Search** finds pages, entries, transcript excerpts and messages from one field.

The new journal starts empty. Earlier cards, topics and conversations are not imported. Earlier transcripts stay in the untouched legacy database and do not appear in this journal.

## Install and set up

ADMH requires an ARM64 device running Android 11 or later. Download the APK from the **Assets** section of the latest release and open it. Android may ask you to allow installation from the app that opened the file.

1. Grant microphone access and **All files access**, and allow unrestricted battery use. Notifications and location are optional. Allowing location during setup turns on location recording. Choose precise location for street and venue matching. You can change permissions later in **Settings → Permissions**.
2. Download the speech recognition model. The local embedding and speaker recognition models are optional.
3. Connect a provider supporting the OpenAI Responses API with function calling, or skip this step for local transcription only. Automatic journal entries and pages require a connected model.

Voice enrollment is optional and limited to your own voice. ADMH can mark your speech in transcripts. Other speakers remain unnamed.

After setup, official builds can check GitHub Releases for updates at most once per day when brought to the foreground. You can also check manually in **Settings → About**. ADMH only downloads after you choose to, verifies the APK, and opens Android’s installer so you can confirm.

## Data and privacy

Voice activity detection, transcription, speaker matching, and embedding generation run on your device. Chat and background organization send relevant text to the provider you configure, not microphone audio. Depending on the task, that text can include transcript excerpts, journal entries, candidate page names and descriptions, chat history, or saved preferences. Only record conversations you have permission to record.

Audio retention is off by default. When enabled, new recordings are kept as 16 kHz mono signed 16-bit little-endian PCM files in `ADMH/recordings/retained/` after transcription. Turning retention off leaves existing files in place.

Recording location is optional and off by default. During speech, ADMH reuses recent system fixes or asks Android's network provider for a single fix at most once every ten minutes during continuous recording. Location lookup runs independently from audio capture and transcription. A nearby place describes the phone's surroundings when speech was recorded. It cannot establish a visit or the location of someone mentioned in a transcript.

Address lookup is offline by default. The app uses selected [GeoNames](https://www.geonames.org/) cities under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), administrative boundaries in the Guangdong region and named streets and places in Shenzhen. The [offline address dataset](app/src/main/assets/nearby-places) is derived from [© OpenStreetMap contributors](https://www.openstreetmap.org/copyright) and distributed under [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Coverage varies. With precise permission, you can separately enable **Online address lookup** under **Recording & transcripts**. When offline coverage is insufficient, Android may then send coordinates to its geocoding provider.

ADMH stores only rounded coordinates and resolved names in encrypted app-private storage excluded from backups. Turn off location recording to disable collection, online lookup and chat access, then choose **Clear recorded locations** to remove history. Chat can filter by district, street and venue on the device. The location tool returns recording times and entry IDs to the configured chat provider. It includes a city name only when the local catalog explicitly identifies it as shareable. Coordinates, other localities and detailed addresses stay out of tool results.

The shared `ADMH/` directory holds the SQLite database (`memory/journal.db`), downloaded models (`models/`), and pending or retained recordings (`recordings/`). Files in that directory can remain after uninstalling the app. ADMH keeps provider settings and API credentials separate in app-private storage, encrypted with a key managed by Android Keystore.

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

Voice activity detection, transcription, optional speaker matching and transcript embeddings run on the device. New transcripts enter a local queue. The configured provider organizes a batch from one day into parent and child entries, classifies each entry and links it to pages. Saving the entries, their source references and page links, and removing the batch from the queue happen in one SQLite transaction.

Each entry has one identity. Journal dates use the device time zone. Pages and search results open the same record. Background processing automatically summarizes days with new or changed entries, including today.

After event review, the app uses shared pages and keywords to find candidate entries on the device. The configured model checks whether a later entry directly follows up on an earlier one. Each accepted reference works in both directions. Edits and merges trigger another check. Existing journal entries are processed in batches after upgrade. This uses additional model requests.

## Contributing

Open an [issue](https://github.com/locusable-studio/ADMH/issues) for bug reports or feature requests. For bugs, include the app version, Android version, and steps to reproduce. Remove recordings, transcripts, credentials, and other private data before attaching logs or screenshots. For code changes, include a short description and how you tested them in your pull request.

## License

Copyright © 2026 Locusable Studio

ADMH is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components are covered by their [respective licenses](third_party/README.md).
