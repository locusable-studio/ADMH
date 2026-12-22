# ADMH

[![Android release build](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml/badge.svg)](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml)
![App version](assets/badges/version.svg)
![Android 11 or later](assets/badges/android.svg)

ADMH (All-Day-Memory Harness) turns conversations into a searchable journal on Android. It transcribes speech offline on your device. Connect an AI provider to organize conversations into events, follow decisions across days, and ask questions about what you discussed.

[**Download the latest APK**](https://github.com/locusable-studio/ADMH/releases/latest) · [Set up](#install-and-set-up) · [Chat examples](#ask-about-your-journal) · [Privacy](#data-and-privacy) · [How it works](#how-it-works)

## Features

### Follow a decision across days

> What time did we settle on for Sunday’s screening? Did I tell everyone?

The answer is spread across three conversations with the [film club](#screenshots).

| Monday | Thursday | Friday |
| --- | --- | --- |
| Nina suggests 6 PM. | The club agrees on 7 PM. | You confirm you sent the new time. |

Open Thursday’s decision in **Journal**. Look under **Earlier entries** for Monday’s proposal and **Follow-ups** for Friday’s update. Related entries with matching timestamps appear under **Recorded at the same time**. Follow any link to read the entry and check the original transcript.

ADMH links direct replies, corrections, changes of plan, and task outcomes. If nobody explained the time change, the assistant can tell you what changed without guessing why.

### From a conversation to a journal

- In **Journal**, progress on one issue stays in a single entry. If a later conversation that day covers another aspect of the same decision, ADMH can group the original entry and the new one under a shared heading. For example, a release plan may have separate topics for rollout and rollback. Unrelated decisions from the same meeting stay separate.
- In **Transcripts**, choose a date to read timestamped passages or jump to the entries they support. Use **Search** to find transcripts across days.
- In **Entities**, follow a person, project, place, or film across days. The assistant checks nicknames and alternate spellings against past entries to match the right person, even when names overlap. Tap a linked name in the journal or transcript to open its details. Chat can filter entities by creation date. Older entities without a recorded creation time remain searchable by name.
- In **Chat**, ask how a plan changed. The assistant can follow links and check the surrounding conversation. Expand **Activity** to see what it looked up.

<details>
<summary><strong>Daily summaries, tasks, and the home screen widget</strong></summary>

- **Review a day.** Calendar dots mark days with entries or transcripts. A second color marks days with a **Daily summary**, a short journal that weaves together events and corrections from the day. It supports Markdown headings, lists, and quotes.
- **Track commitments.** The **Categories** button in **Journal** shows the number of open tasks and opens **Tasks** first. Search open and completed tasks by title, description, or parent event. Check off a task, reopen it, undo a status change, or choose **View in journal** to return to its original day.
- **Organize entries.** ADMH starts with **Item locations**. Describe what belongs in a category, what the title and body should contain, and choose an icon, or ask Chat to create one. Open a journal entry to see the same subject’s history in that category, newest first.
- **Read from your home screen.** The **ADMH Journal** widget groups today’s entries by event. Tap an entry to open it.

Events and subtopics in the journal list show counts of related entries across days, such as *Earlier 2 · Same time 1 · Later 3*.

</details>

## Screenshots

At Thursday’s breakfast, a fictional film club agrees on the screening time, finds a spare HDMI adapter, and splits the bill. All four tabs draw on the same conversation.

<table>
  <tr>
    <td align="center"><img src="assets/screenshots/journal.png" width="280" alt="Daily summary, breakfast bill, and Sunday screening plans with a task to notify the club"><br><strong>Journal</strong></td>
    <td align="center"><img src="assets/screenshots/transcripts.png" width="280" alt="Timestamped conversation about the bill and screening time, with the user’s speech marked Me"><br><strong>Transcripts</strong></td>
  </tr>
  <tr>
    <td align="center"><img src="assets/screenshots/pages.png" width="280" alt="Recently linked entities for the film club, Marco, the community hall, and the diner"><br><strong>Entities</strong></td>
    <td align="center"><img src="assets/screenshots/chat.png" width="280" alt="Answers about the screening time, the spare HDMI adapter, and each person’s share of breakfast"><br><strong>Chat</strong></td>
  </tr>
</table>

## Ask about your journal

Use **Search** from any tab to find a keyword in entities, entries, transcripts, or chat messages. If you remember the idea but forget the words, enable **Semantic search** with the local embedding model and ask in **Chat**.

| Try asking | What the assistant can do |
| --- | --- |
| “How did the club’s plans change over the past month?” | Combine daily summaries with individual entries, group updates by event, and separate proposals from decisions and follow-ups. |
| “When I said ‘tomorrow’ at breakfast, which day did I mean?” | Interpret relative dates and times from the original statement and check for later changes. |
| “Did I volunteer to test the sound, or did I just mention Marco?” | Search your own speech using your voiceprint. Check nearby lines to distinguish who spoke, who was mentioned, and who agreed to act. |
| “How many meetings did we have last month? Show me the second one.” | Count events once, even if they have subtopics. Look up entries or transcripts by position, from either end of a date range. |
| “What did we discuss near the diner?” | With [location recording](#data-and-privacy) enabled, find conversations recorded near a city, district, street, or venue. |
| “What did I ask you about the projector last week?” | Look up earlier chat messages and continue the discussion. |

You can combine questions and edits in one message. The assistant works through them in order. When a change needs confirmation, you can see your progress, skip that task, or cancel the remaining tasks.

<details>
<summary><strong>Correct an entry, organize entities, or undo a change</strong></summary>

- **Edit a passage.** Ask to change a title, rewrite the body, or replace just one phrase. The original transcript stays intact.
- **Regroup events.** Ask to merge two entries from the same meeting on the same day, or split unrelated discussions into separate events. Tasks and source passages stay with the relevant event.
- **Fill in missing links.** Try “Find earlier mentions of Marco and link them to his entity.” The assistant checks journal entries and transcripts, then proposes links for matching mentions. It can create an entity if needed.
- **Correct a name.** Rename an entity and keep the old name as an alias, add or remove nicknames, or merge duplicate entities. If two people share a name, move just the entries linked to the wrong person. Deleting an entity keeps its entries and transcripts.
- **Review changes.** Ask what the assistant changed, then ask it to undo a specific change. See [when ADMH asks for confirmation](#changes-made-through-chat).

</details>

## Install and set up

ADMH requires an ARM64 device running Android 11 or later. Download the APK from the **Assets** section of the latest release and open it. Android may ask you to allow installation from the app that opened the file.

**Upgrading an older journal?** Save any income, expense, and measurement entries you still need before upgrading from 2026.12.17 or 2026.12.18. The upgrade removes these entries, moves item records to **Item locations**, and queues affected days for new summaries. Original transcripts stay on your device.

If your journal already went through that change, ADMH cannot tell which days lost entries. Existing summaries from those database versions appear as **Archived daily summary**. You can still read them locally. Chat uses the current entries. Open an archived summary and select **Regenerate from current entries** to replace it using the configured model when eligible entries remain.

**Upgrading from the previous memory system?** The journal starts empty. ADMH does not import earlier cards, topics, or chats. Earlier transcripts remain in the original database and do not appear in the new journal.

1. Grant microphone access and **All files access**, and allow unrestricted battery use. Notifications and location are optional. Allowing location during setup turns on location recording. Choose precise location for street and venue matching. You can change permissions later in **Settings → Permissions**.
2. Download the speech recognition model. The local embedding and speaker recognition models are optional.
3. For automatic journal entries, linked entities, and chat, choose the **OpenAI** or **DeepSeek** preset, or enter a base URL under **Custom**. Test the connection with a model that supports the OpenAI Responses API with function calling. For local transcription only, skip this step and connect later in **Settings → Models**.

Tap **Not recording** at the top of any tab to start recording. Tap **Recording** to pause. For quick access, add the **All-day recording** tile to Android Quick Settings. You can start and stop from the tile or stop from the notification.

<details>
<summary><strong>Customize recording, transcripts, and journal preferences</strong></summary>

Open **Settings** to tailor what ADMH captures and how you read it.

| Setting | What you can change |
| --- | --- |
| **Recording & transcripts** | Resume interrupted recording when you reopen ADMH. A manual stop stays in effect. Show emotion and sound tags such as laughter, applause, and music. Hide short replies like “mm” without changing journal processing. |
| **My voiceprint** | Enroll your voice to label matching speech **Me** in transcripts. Other speakers remain unnamed. You can re-record or delete your voiceprint. |
| **Vocabulary** | Add names, companies, and technical terms to improve future transcripts. Choose highlight colors for words you want to spot in transcripts and entries. |
| **Journal preferences** | Tell the assistant what to prioritize or skip when organizing future entries. You can also change preferences and vocabulary through Chat. |
| **Appearance & language** | Choose English, Simplified Chinese, or the system language. Switch between light and dark themes or use wallpaper colors on Android 12 and later. |

</details>

<details>
<summary><strong>Manage local models and check token usage</strong></summary>

In **Settings → Models**, preload the speech, speaker, or embedding model for faster startup at the cost of extra memory. Open **Embedding model** to enable semantic search, check indexing progress, or rebuild the index.

In **Settings → Token usage**, view trends by day, week, month, year, or all time. Compare requests and tokens used for chat, journal organization, event linking and daily summaries. Earlier event reviews remain in usage history. ADMH counts each model request on the day it runs, including work on earlier recordings. ADMH shows input and output totals and, when the provider reports it, the number of cached input tokens.

</details>

### Changes made through chat

Chat saves a new note directly when you ask it to. Other changes require confirmation by default. To let Chat apply explicit requests automatically, turn on **Settings → Chat settings → Danger zone → Auto-apply all changes from chat**. This setting covers entries, entities, categories, preferences and vocabulary, including deletions, merges, splits, bulk edits and undo. It must be on both when you send the request and when the app applies the change.

With auto-apply on, Chat applies each requested change after local data checks, including new notes, follow-up steps and retries. It skips the separate model review and never asks for confirmation. If a target is ambiguous, required data is missing or a record has changed, Chat skips that change and explains why. Enabling auto-apply dismisses earlier pending proposals without executing them.

With auto-apply off, Chat asks for confirmation before changing existing records. For a new note, it sends your request, the current task, any clarification and the proposed text to your configured model to check whether you asked to save it directly.

When you ask for several changes together, Chat works through them in order and checks the result of each change. Chat preserves the model’s words. Confirming an edit updates Activity on that message. A completed change and its activity are saved together. When Android restores an interrupted conversation, Chat checks the latest saved message and offers a retry for the unfinished step. Reopening the app does not repeat actions or approve pending changes.

### Updates

Official builds check GitHub Releases for updates when you open the app, at most once a day. You can also check manually in **Settings → About**. If you choose to download an update, ADMH verifies the APK and opens Android’s installer for you to confirm.

## Data and privacy

Only record conversations you have permission to record. Voice activity detection, transcription, speaker matching, and embedding generation run on your device. Microphone audio stays on your device. Chat and background organization send relevant text to your configured provider. Depending on the task, that can include transcript excerpts, journal entries, candidate entity names and descriptions, chat history, or saved preferences.

Audio retention is off by default. When enabled, new recordings are kept as 16 kHz mono signed 16-bit little-endian PCM files in `ADMH/recordings/retained/` after transcription. Turning retention off leaves existing files in place.

Recording location is optional and off by default. During speech, ADMH reuses recent system fixes or asks Android's network provider for a single fix at most once every ten minutes during continuous recording. Location lookup runs independently from audio capture and transcription. A nearby place describes the phone's surroundings when speech was recorded. It cannot establish a visit or the location of someone mentioned in a transcript.

Address lookup is offline by default. The app uses selected [GeoNames](https://www.geonames.org/) cities under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), administrative boundaries in the Guangdong region and named streets and places in Shenzhen. The [offline address dataset](app/src/main/assets/nearby-places) is derived from [© OpenStreetMap contributors](https://www.openstreetmap.org/copyright) and distributed under [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Coverage varies. With precise permission, you can separately enable **Online address lookup** under **Recording & transcripts**. When offline coverage is insufficient, Android may then send coordinates to its geocoding provider.

ADMH stores only rounded coordinates and resolved names in encrypted app-private storage excluded from backups. Turn off location recording to disable collection, online lookup and chat access, then choose **Clear recorded locations** to remove history. Before searching recorded locations, ADMH asks the configured model whether the current request explicitly calls for that search. This separate check receives the request, any clarification and the requested place filters. It receives no recorded locations or chat history. Chat can filter by district, street and venue on the device. The location tool returns recording times and entry IDs to the configured chat provider. It includes a city name only when the local catalog explicitly identifies it as shareable. Coordinates, other localities and detailed addresses stay out of tool results.

The shared `ADMH/` directory holds the SQLite database (`memory/journal.db`), downloaded models (`models/`), and pending or retained recordings (`recordings/`). Files in that directory can remain after uninstalling the app. ADMH keeps provider settings and API credentials separate in app-private storage, encrypted with a key managed by Android Keystore.

## Build from source

The release workflow launches Gradle with JDK 17. The Gradle daemon uses JDK 25, which Gradle can download automatically. Install Android SDK Platform 37.0, Build Tools 36.0.0, NDK 28.2.13676358, and CMake 3.22.1. Open the project in Android Studio or run the Gradle wrapper from the repository root.

```sh
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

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
    Queue -->|Oldest first| Organize["AI journal organization"]
    Organize -->|Facts, topics and links| Journal[("Local SQLite journal")]
    Journal -->|Related events and sources| Organize
    Journal -->|Entries before 23:30| Summarize["Save daily summary"]
```

Transcription works offline. ADMH keeps timestamped passages on the device. Passages marked as low information stay on the device. ADMH excludes them from journal extraction, surrounding context, and transcript tools in Chat.

ADMH groups remarks about the same event and keeps concrete experiences, preferences, feedback, alternatives, and open questions even when there is no final decision. Greetings and repeated acknowledgements can stay in the transcript. A short correction can update a previous decision.

ADMH combines related passages as it writes each journal entry. A meeting or discussion can have one entry with separate topics for decisions that need their own follow-up. Later batches can add a topic to that entry or update an existing one. A change to a meeting time updates the same note. ADMH saves the entries, sources and entity links together, without a separate model review.

ADMH schedules extraction after 45 seconds without an eligible transcript arrival. During continuous speech, a batch of 256 passages or 12,000 characters also triggers extraction. Finishing a batch checks whether the next batch is already full. A periodic Android job provides an additional wake-up.

ADMH processes up to 256 passages in recording order. Pauses, recording changes, and batch boundaries do not by themselves end an event. If a correction drops all proposed entries, the batch stays pending. Persistent format errors narrow processing to the earliest passage. If that passage fails alone, ADMH retries it after 30 seconds. Later passages stay queued until it succeeds. Network recovery triggers processing immediately. A separate 30-second retry covers transient connection errors. ADMH respects explicit retry times from the provider.

With semantic search enabled, ADMH uses on-device passage and journal vectors to find earlier events, including those described in different words. Recent events remain available while indexing catches up or when vectors are unavailable. In one extraction request, the assistant considers complete event families and identifies direct links both within the batch and to earlier entries. A separate worker can still process links queued by manual edits or older versions. When a provider rejects an oversized request, ADMH reduces optional history and remembers that choice for the pending passage. An excerpt can support an addition but cannot authorize replacing a complete entry. A smaller batch gets a fresh selection of relevant history. ADMH splits a single oversized passage in order, checkpoints each part, and saves the result only after every part succeeds.

ADMH orders facts by the time of the original speech. A delayed earlier correction remains searchable without replacing a newer decision. When an event gains another topic, the summary can cite the sources of all its topics. Users can still edit the journal without automatic changes overwriting their text.

ADMH schedules the daily summary for **23:30 in the device’s time zone**. It uses titles, descriptions, and subtopics from midnight up to that cutoff. ADMH processes later passages separately so they stay out of the summary even if pending work or a network outage delays it. If an earlier passage arrives late and changes the journal, ADMH updates the affected daily summary. Archived summaries remain unchanged. Source transcripts and task completion flags stay out of this summary request.

### Chat and retrieval

```mermaid
flowchart TD
    Chat["Chat"] <-->|Prompt and reply| Agent["On-device agent"]
    Agent <-->|Text and tool requests| Provider["Model provider"]
    Agent <-->|Tool calls and results| Tools["Local retrieval"]
    Tools --> Keywords["Keyword search"]
    Tools --> Linked["Links and sources"]
    Tools -.-> Semantic["Optional semantic search"]
    Keywords --> Records[("Local SQLite records")]
    Linked --> Records
    Semantic --> Vectors[("On-device vector index")]
    Agent -->|Proposed edits| Checks["Validate changes"]
    Checks <-->|New note intent when auto-apply is off| Provider
    Checks -->|Confirm if required| Records
```

The time skill turns a date request into a local calendar range. The same range applies across searches and subsequent pages of results. An entity search uses its creation time. A journal search uses the entry time.

The on-device agent starts with basic search and reading tools and enables additional tools as needed. Skills unlock the tools that prepare changes. Loading a skill never authorizes a change. For example, to find the projector adapter, it can search journal entries, follow a link to the camera bag entity, and check the original transcript. The app sends relevant text to the provider and streams the answer back to Chat.

With semantic search enabled and the embedding model installed, a background worker indexes transcripts, journal entries, and entities on the device. The assistant can then find related passages even when your question uses different words. Chat history remains searchable by keyword.

For requests that change the journal, ADMH validates the proposed changes and applies the [chat confirmation rules](#changes-made-through-chat) before saving them.

## Contributing

For suspected vulnerabilities, follow the [security policy](SECURITY.md) to report them privately.

See the [contribution guide](CONTRIBUTING.md) to report a bug, suggest a feature, or submit a pull request. The [product principles](PRODUCT.md) explain how we evaluate new features.

## License

Copyright © 2026 Locusable Studio

ADMH is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components are covered by their [respective licenses](third_party/README.md).
