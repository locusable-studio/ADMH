# Contributing to ADMH

You can help by reporting a bug, suggesting a feature, improving the docs or translations, or submitting a code change.

## Protect private data

Use fictional conversations and places in examples, tests, and screenshots. Never upload personal recordings, transcripts, journal databases, voiceprints, or location history. Check logs and screenshots for names, notifications, API keys, and other private details before sharing them.

If your change affects [data and privacy](README.md#data-and-privacy), explain what stays on the device and what leaves it.

## Report a bug

If you suspect a vulnerability or a leak of private data, [report it privately](SECURITY.md#report-a-vulnerability-privately). Keep sensitive details out of public issues and pull requests.

Search [existing issues](https://github.com/locusable-studio/ADMH/issues) for the same problem. If you find a match, add any new details there. Otherwise, [open a bug report](https://github.com/locusable-studio/ADMH/issues/new) and include the following details.

- Your ADMH version, Android version, and device model.
- The shortest steps that reproduce the problem, including any relevant settings.
- What happened and what you expected.

Here’s how to describe a tap target problem without sharing a real journal entry.

> In Journal, an entry says “Meet Nina on Friday.” Only “Nina” is underlined. Tapping “on” opens Nina’s page. I expected it to open the journal entry.

## Suggest a feature

In your [feature request](https://github.com/locusable-studio/ADMH/issues/new), describe a situation where ADMH falls short and the outcome you want. The [product principles](PRODUCT.md) and [one-week test](PRODUCT.md#the-one-week-test) explain how we evaluate ideas.

> We rescheduled a meeting twice. When I search for it a week later, I have to open three entries to find the final time. I’d like to see the agreed time first and be able to check the conversation where we decided it.

## Build and test

Follow [Build from source](README.md#build-from-source) to set up the Android toolchain. Run this command from the repository root to build the debug APK.

```sh
./gradlew :app:assembleDebug
```

For Android instrumentation tests, use a dedicated ARM64 device or emulator with fictional data. Install the debug APK, grant **All files access**, and connect only that test device. Then run the instrumentation suite.

```sh
./gradlew :app:connectedDebugAndroidTest
```

Choose checks that cover the behavior you changed.

- **UI and translations** — Keep [English](app/src/main/res/values) and [Simplified Chinese](app/src/main/res/values-zh) strings in sync. Check both languages on a narrow screen with larger text.
- **Journal and Chat** — Follow a correction across the affected tabs and verify that the original transcript stays intact.
- **Recording and storage** — Test interruption and recovery. For schema changes, check that an older test database upgrades without losing records.

## Open a pull request

Create a branch from `main`, such as `fix/entity-taps`. Keep each pull request focused on one change and target `main`. Use a short commit message such as `fix: keep entity taps within linked text`.

Explain the problem, what changed, and how you verified it. Link any related issue. For a bug fix, include a regression test or reproducible steps. For a visual change, share before-and-after screenshots if possible. Mention any checks you couldn’t run.
