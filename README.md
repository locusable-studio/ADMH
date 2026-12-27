# ADMH

[![Android release build](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml/badge.svg)](https://github.com/locusable-studio/ADMH/actions/workflows/android-release.yml)
![App version](assets/badges/version.svg)
![Android 11 or later](assets/badges/android.svg)

ADMH (All-Day-Memory Harness) is a searchable journal for Android. It transcribes conversations offline on your device. Connect an AI provider to turn a meeting into an overview, expandable topics and tasks. You can follow a decision across days, ask what changed and open the transcript behind an entry.

[**Download the latest APK**](https://github.com/locusable-studio/ADMH/releases/latest) · [Screenshots](#screenshots) · [Set up](#install-and-set-up) · [Chat examples](#ask-about-your-journal) · [Privacy](#data-and-privacy) · [How it works](#how-it-works)

## Features

### Follow a decision across days

> What time did we settle on for Sunday’s screening? Did I tell everyone?

A fictional film club discusses the same screening three times.

| Monday · Proposal | Thursday · Decision | Friday · Follow-up |
| --- | --- | --- |
| Nina suggests 6 PM. | The club agrees on 7 PM at the Community Hall. | You say you sent the new time to everyone. |

The **Sunday Film Club meeting** entry in **Journal** shows the agreed time. Tap **3 topics** to expand or collapse the room booking, projector setup and your task to notify the club. Open the meeting to find Nina’s proposal under **Earlier entries** and Friday’s update under **Follow-ups**. Tap **Transcripts** to check the original words.

### Screenshots

These screenshots use fictional conversations. Follow the meeting back to the transcript, or trace the spare adapter from the projector case to the camera bag.

<table>
  <tr>
    <td align="center"><strong>Journal</strong><br><img src="assets/screenshots/journal.png" width="280" alt="Daily summary, an item location and the film club meeting with three expanded topics"></td>
    <td align="center"><strong>Entry details</strong><br><img src="assets/screenshots/meeting.png" width="280" alt="Thursday’s meeting links to Monday’s 6 PM proposal and Friday’s update"></td>
    <td align="center"><strong>Transcripts</strong><br><img src="assets/screenshots/transcripts.png" width="280" alt="Timestamped speech with Me labels and links to the meeting and room booking"></td>
  </tr>
  <tr>
    <td align="center"><strong>Item locations</strong><br><img src="assets/screenshots/history.png" width="280" alt="Timeline tracing the spare HDMI adapter from a drawer to a projector case and then a camera bag"></td>
    <td align="center"><strong>Entities</strong><br><img src="assets/screenshots/pages.png" width="280" alt="People, places and objects with descriptions and linked entry counts"></td>
    <td align="center"><strong>Chat</strong><br><img src="assets/screenshots/chat.png" width="280" alt="Answers about the screening time, the spare adapter and whether the club was notified"></td>
  </tr>
</table>

### From a conversation to a journal

- **Meetings.** ADMH can add a topic when the discussion changes subject and update an existing topic when someone corrects a detail. A related discussion on a different day can link back to the earlier entry. Links between entries with matching timestamps appear under **Recorded at the same time**.
- **Transcripts.** Open the source passages of a journal entry or find timestamped speech through Search. With **My voiceprint** set up, matching speech is marked **Me**.
- **Entities.** Tap a linked name in a transcript or journal entry, or find it through Search, to see a person, project, place or object across days. ADMH uses names, aliases and the surrounding discussion to match mentions.
- **Daily summaries.** Calendar dots mark days with entries or transcripts. A second color marks days with a summary. Open the summary at the top of **Journal** to read the day’s highlights and browse the entries behind them.
- **Home screen widget.** The **ADMH Journal** widget groups today’s entries by event and follows the app’s light, dark or system theme. On Android 12 and later it can also use your wallpaper colors. Tap an entry to open it.

### Tasks and categories

Open **Tasks** or **Categories** from the bottom navigation. Tasks has open and completed lists with counts. Categories opens the first category, and you can scroll the category tabs horizontally when they no longer fit.

**Track a commitment.** ADMH can create a task when you make a direct commitment in speech that matches your voiceprint, such as “I’ll send everyone the new start time.” Search open and completed tasks by title, description or parent event. Check off a task, undo a status change or reopen a completed task.

**Find the latest update.** The built-in **Item locations** category shows the latest location for each item. Tap the box icon beside *Spare HDMI adapter* to see its timeline, newest first. You can open the transcript for a specific move.

**Define your own category.** Describe what qualifies and what belongs in the title and body. For example, “Track loaned books. Use the book title as the heading and include only the borrower and return date in the body.” ADMH uses this description when creating or updating entries and leaves unrelated conversation out. You can also create a category in Chat.

When you create a category and pause while typing its description, ADMH sends the description to your configured model to suggest a name and icon. It fills in only what you haven’t chosen yourself. You can enter your own values and save without waiting. Editing an existing category doesn’t request suggestions.

## Ask about your journal

Use **Search** from Journal or Chat to find a keyword across entities, entries, transcripts and chat messages. If you remember the idea but forget the words, enable **Semantic search** with the local embedding model and ask in **Chat**. Expand **Activity** to see what the assistant looked up.

| Try asking | What the assistant can do |
| --- | --- |
| “How did the club’s plans change over the past month?” | Combine daily summaries with individual entries, group updates by event, and separate proposals from decisions and follow-ups. |
| “When I said ‘tomorrow’ at breakfast, which day did I mean?” | Interpret relative dates and times from the original statement and check for later changes. |
| “Did I volunteer to test the sound, or did I just mention Marco?” | Search your own speech using your voiceprint. Check nearby lines to distinguish who spoke, who was mentioned, and who agreed to act. |
| “How many meetings did we have last month? Show me the second one.” | Count events once, even if they have subtopics. Look up entries or transcripts by position, from either end of a date range. |
| “What did we discuss near the diner?” | With [location recording](#data-and-privacy) enabled, find conversations recorded near a city, district, street, or venue. |
| “Which people first came up in the journal this week?” | Check the earliest linked entry for each person, even if the entity was created later. |
| “What did I ask you about the projector last week?” | Look up earlier chat messages and continue the discussion. |

You can combine questions and edits in one message. Chat loads the task planning skill when it identifies multiple goals or finds several records that need separate edits. It then works through the list in order. With [auto-apply](#changes-made-through-chat) off, you can review a proposed change, skip it or cancel the remaining tasks. When the list finishes, the model automatically reads your original request and all the results to give one overall answer. Individual results remain available under **Activity** even if the summary fails.

While Chat is working, type a correction such as “Only look at last week” and send it. Chat saves the instruction, cancels the previous request and replans the remaining work. You can also use **Stop answering**. Both actions leave completed changes in place.

<details>
<summary><strong>Correct an entry, organize entities, or undo a change</strong></summary>

- **Edit a passage.** Ask to change a title, rewrite the body, or replace just one phrase. The original transcript stays intact.
- **Manage tasks and topics.** Try “Add a projector setup topic to the film club meeting” or “Mark the task to notify the club as done.” You can also reopen a task, change its wording or delete a single topic.
- **Regroup events.** Ask to merge two entries from the same meeting on the same day, or split unrelated discussions into separate events. Tasks and source passages stay with the relevant event.
- **Fill in missing links.** Try “Find earlier mentions of Marco and link them to his entity.” Chat can check entries and transcripts, reuse an existing entity or create one, and link several entries in one request.
- **Manage entities.** Create an entity before linking it to an entry, edit its description, or rename it and keep the old name as an alias. You can also edit nicknames or merge duplicates. If two people share a name, move just the entries linked to the wrong person. Deleting an entity keeps its entries and transcripts.
- **Manage categories.** Ask Chat to edit a category, reorder categories or move an entry. Deleting a category keeps its entries.
- **Review changes.** Ask what the assistant changed, then ask it to undo a specific change. See [when ADMH asks for confirmation](#changes-made-through-chat).

</details>

## Install and set up

ADMH requires an ARM64 device running Android 11 or later. Download the APK from the **Assets** section of the latest release and open it. Android may ask you to allow installation from the app that opened the file.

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
| **Highlighted words** | Choose colors for terms you want to spot in transcripts and entries. Highlights only affect how text is displayed. |
| **Journal preferences** | Tell the assistant what to prioritize or skip when organizing future entries. You can also change preferences and highlighted words through Chat. |
| **Appearance & language** | Choose English, Simplified Chinese, or the system language. Switch between light and dark themes or use wallpaper colors on Android 12 and later. |

</details>

<details>
<summary><strong>Manage local models and check token usage</strong></summary>

In **Settings → Models**, preload the speech, speaker, or embedding model for faster startup at the cost of extra memory. Open **Embedding model** to enable semantic search, check indexing progress, or rebuild the index.

In **Settings → Token usage**, view trends by day, week, month, year, or all time. Compare requests and tokens used for chat, journal organization, event linking and daily summaries. Earlier event reviews remain in usage history. ADMH counts each model request on the day it runs, including work on earlier recordings. ADMH shows input and output totals and, when the provider reports it, the number of cached input tokens.

</details>

### Changes made through chat

Choose how Chat handles edits in **Settings → Chat settings → Danger zone → Auto-apply all changes from chat**.

| Setting | What happens |
| --- | --- |
| **Off** (default) | Review changes before they take effect. For a new note, the configured model checks your request, the current task, any clarification and the proposed text. An explicit request to save the note can go through directly. |
| **On** | Chat applies the changes you request after local checks, without a second model approval or a confirmation prompt. This includes follow-up steps, retries, deletions, merges, splits and undo. |

Auto-apply must be on when you send the request and when the app applies the change. Enabling it dismisses older proposals without running them. If the target is ambiguous, required information is missing or the record has changed, Chat skips the change and explains why.

When a request covers several records, Chat handles each one in a separate step. You can undo each step individually. Changes to the title and body of the same entry stay together. Merging, splitting and reordering each count as a single operation.

Chat shows the result of a change only after it succeeds. If you review a change first, the result replaces the preview in the same message. Chat saves the change, reply, **Activity** and task progress in one transaction.

If Android interrupts a request, reopening Chat resumes the unfinished step when the model is configured and the auto-apply setting still matches. Chat can rerun local lookups to refresh the evidence. If only the summary was interrupted, Chat regenerates just the summary. A proposal awaiting review must be rebuilt before you can save it. Stopped requests stay stopped.

### Updates

Official builds check GitHub Releases for updates when you open the app, at most once a day. You can also check manually in **Settings → About**. If you choose to download an update, ADMH verifies the APK and opens Android’s installer for you to confirm.

## Data and privacy

Only record conversations you have permission to record. Voice activity detection, transcription, speaker matching and embedding generation run on your device. Microphone audio stays on your device. Chat and background organization send relevant text to your configured provider. Depending on the task, this can include transcript excerpts, journal entries, entity names and descriptions, category rules, chat history and saved preferences.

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

The rounded blue boxes show what the configured AI provider does. ADMH handles recording, transcription, search and storage on the device.

### Capture and journal organization

```mermaid
flowchart TD
    Mic["Microphone"] -->|Voice activity detection| Audio[("Pending audio chunks")]
    Audio --> ASR["Offline transcription"]
    Audio -.-> Speaker["Optional voice matching"]
    ASR -->|Correct with entity names| Text[("Local transcripts")]
    Speaker -.->|Me labels| Text
    Text -->|Eligible speech| Queue["Queue in recording order"]
    Index["Optional local vectors"] -.-> History["Prior events and entities"]
    History --> Context["Prepare up to 256 passages"]
    Queue --> Context
    Rules["Categories and preferences"] --> Context
    Context -->|Selected text| Model("Model groups events and topics")
    Model --> Check["Check sources, links and revisions"]
    Check -->|One transaction| Journal[("SQLite journal")]
    Journal -->|Entries before 23:30| Summary("Model writes daily summary")
    Summary -->|Save locally| Journal

    classDef default fill:#F4F7FA,stroke:#9CAFC1,color:#22354A
    classDef provider fill:#DCEBFF,stroke:#5087CA,color:#123967
    class Model,Summary provider
```

**Capture and scheduling.** ADMH stores timestamped speech locally. It excludes passages marked as low information from journal extraction, surrounding context and Chat’s transcript tools. Processing normally starts after 45 seconds without a new eligible passage. During continuous speech, 256 pending passages or 12,000 characters also trigger processing. Each batch contains up to 256 passages. If another full batch is ready, processing can continue immediately.

**Names in transcripts.** After offline recognition, ADMH checks new transcripts against the primary names of all entities on the device. It can correct Chinese names that sound the same, including tones, and restore capitalization in names like ADMH. It leaves single characters and ambiguous matches unchanged. Renaming or deleting an entity leaves past transcripts intact.

**Continuity across batches.** ADMH considers recent events, the intervening conversation and unfinished passages. With semantic search enabled, it also uses local embeddings to find relevant entries and entities. A continuous meeting can span batches and recording restarts. After a switch to a separate discussion or 10 minutes without speech about the event, ADMH records a return to it separately and can link it to the earlier event. Returning to a previous agenda item within the same meeting starts a new topic.

**Saving a batch.** The model returns topics, references to supporting passages, entity matches, category assignments and direct links together. ADMH checks the references and verifies that the input records have not changed. It saves the results and advances the queue in one SQLite transaction. A separate worker handles links queued by manual edits or older versions. Facts keep the time of the original speech, so a late correction from an earlier conversation can remain searchable without replacing a newer decision.

<details>
<summary><strong>Retries and large requests</strong></summary>

ADMH processes the oldest pending speech first. If a request exceeds the model’s context limit, ADMH trims optional history before reducing the batch. A shortened excerpt cannot replace a complete entry. ADMH can split one long passage into ordered parts and save the result after all parts succeed.

If a correction drops every proposed entry, the batch stays pending. Persistent format errors isolate the earliest passage. A failed passage stays ahead of later work. ADMH retries transient connection errors after 30 seconds, wakes when connectivity returns and respects retry times from the provider. A periodic Android job also checks for pending work.

</details>

**Daily summaries.** ADMH schedules the summary for **23:30 in the device’s time zone**. It sends the day’s entry titles, descriptions and nested topics up to that cutoff. Source transcripts and task completion flags stay out of the summary request. Later speech goes into a separate batch. If earlier speech arrives late and changes the journal, ADMH refreshes the affected summary. Archived summaries stay unchanged.

### Chat and retrieval

```mermaid
flowchart TD
    Chat["Chat"] <--> Agent["On-device agent"]
    Agent <-->|Text and tool requests| Model("Configured model")
    Agent <-->|Calls and results| Tools["Local tools"]
    Tools --> Records[("SQLite records")]
    Tools -.-> Vectors[("Local vectors")]
    Agent -->|Requested change| Check["Check targets and revisions"]
    Check -->|Invalid or stale| Stop["Skip and explain"]
    Check -->|Valid| Mode{"Auto-apply?"}
    Mode -->|On| Save["Apply and log in Activity"]
    Mode -->|Off, new note| Intent("Model checks intent")
    Mode -->|Off, other changes| Review["User review"]
    Intent -->|Explicit| Save
    Intent -->|Unclear| Review
    Review -->|Confirmed| Save

    classDef default fill:#F4F7FA,stroke:#9CAFC1,color:#22354A
    classDef provider fill:#DCEBFF,stroke:#5087CA,color:#123967
    class Model,Intent provider
```

**Find the right records.** The agent starts with journal, entity, transcript and date tools. It loads specialized tools for reading summaries, tracing sources and managing categories. Searches run locally and the model receives relevant results. By default, an entity search for a date range finds entities linked to entries in that period. Chat can also filter by the earliest linked entry or an exact creation date. Older entities without a creation date remain searchable by name.

**Resume a request.** The on-device chat log records message references, task plans, tool names, completion status and selected local search parameters. It omits raw tool responses, executable proposals and API credentials. Clearing the conversation also clears this log.

**Match by meaning.** With the embedding model installed and semantic search enabled, a background worker indexes transcripts, entries and entities on the device. Chat can combine keyword and semantic matches. Chat history uses keyword search. Searching by recording location has a [separate privacy check](#data-and-privacy).

**Apply a request.** For each step, ADMH checks the target against the records the tool read and follows the [chat confirmation rules](#changes-made-through-chat). For example, Chat can read several entries, identify mentions of Marco and link them to one entity. If a record changes between reading and saving, the app stops that write.

## Contributing

For suspected vulnerabilities, follow the [security policy](SECURITY.md) to report them privately.

See the [contribution guide](CONTRIBUTING.md) to report a bug, suggest a feature, or submit a pull request. The [product principles](PRODUCT.md) explain how we evaluate new features.

## License

Copyright © 2026 Locusable Studio

ADMH is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components are covered by their [respective licenses](third_party/README.md).
