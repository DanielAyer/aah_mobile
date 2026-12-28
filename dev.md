---
component: aah_mobile
contract: 1
needs: switchboard-at-home@1, sah-agents@2
updated: 2026-12-28
---
# aah_mobile (the phone app): development context

**Start here.** Clone `at_home` from github.com/DanielAyer, then the other repos listed in its `dev/system.md`, all side by side. Run `python3 at_home/dev/devctx.py load aah_mobile` and read its output. It includes this file and the working rules.

On the phone the app is called "Agents-At-Home (AAH)". Until 2026-12-27 it lived in switchboard-at-home under `android/`; its history came with it.

## 1. Now

- **Goal:** settle the app after the memo and inbox release.
- **In progress:** nothing.
- **Done:** the mic fix of 2026-12-18 is confirmed on a real phone (2026-12-28).
- **Next:**
  1. On the phone: force-stop the app while recording a memo, reopen it, and check that the memo is there. Safe recording, the length limit and the longer wait (2026-12-28) have only run against stand-ins for Android.
  2. Test memos end to end: record offline, reconnect, simon gets them in order; reorder, schedule, delete.
  3. Test messages while idle: chime, then tap to play.

## 2. Contract

What an agent or the trunk hub can expect from the phone.

### On the trunk

- Registers with format `audio`, kind `user`, under a name the user picks (default `phone-<model>`). It receives audio only.
- Sends 16 kHz mono PCM in 640-byte frames.
- Is registered only while the app is connected. There's no background service, so expect it to vanish when the app isn't on screen.
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/Protocol.kt :: const val VERSION = 3$ -->
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/Protocol.kt :: const val AUDIO_IN_RATE = 16000$ -->
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/Trunk.kt :: put\("format", "audio"\)\.put\("kind", "user"\) -->

### In a session

| Phase | Mic | What an agent should know |
| --- | --- | --- |
| Listening, talking | open | a turn ends after 2 s of silence or 30 s in all |
| Waiting | closed | if nothing arrives in 30 s the mic reopens. A later reply still plays |
| Playing | closed | the user can't interrupt by voice. When the message ends, the mic reopens |

<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/TerminalViewModel.kt :: const val MAX_TURN_MS = 30_000L -->
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/TerminalViewModel.kt :: const val REPLY_TIMEOUT_MS = 30_000L -->
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/TerminalViewModel.kt :: prefs\.getInt\("silence_ms", 2000\) -->
- **Any** app's audio plays during a session, not only the chosen destination's.
- The end of any message reopens the mic. An agent with more to say should keep it in one turn.
- Closing a session tells nobody.

### Outside a session

A message that arrives while the app is connected but idle chimes and waits in the Messages tab until tapped. These messages are held in memory only, so they're lost if the app closes.

### Memos

- Recorded with or without a connection, never during a session. Kept on the phone until delivered. At most 9 min 50 s each: recording stops there by itself.
- Sent to **`simon`**, one at a time, in the user's order, once due.
- Each memo is one audio turn, id `memo-<id>`, with `spool: true`, `memo: <id>` and `recorded_at` (ISO 8601 with offset) in every frame's metadata.
- Removed from the phone on SaH's `delivered`. Kept and marked if nothing was heard. Retried on an error or after 60 s plus the memo's own length without an answer, so **the same memo can arrive twice**; `memo` identifies it.
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/TerminalViewModel.kt :: const val MEMO_TO = "simon" -->
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/TerminalViewModel.kt :: const val MAX_MEMO_MS = 590_000L -->
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/TerminalViewModel.kt :: put\("spool", true\)\.put\("memo", memo\.id\) -->
<!-- check: app/src/main/java/io/github/danielayer/stttts/terminal/TerminalViewModel.kt :: put\("recorded_at", iso\.format -->

### Notices

It acts on `transcribed`, `delivered`, `error`, `ended` and `shutdown`, and ignores the rest, including `paused` and `resumed`. So nothing on screen shows that a context is paused.

### Changes

- **1** (2026-12-27): first written contract.

## 3. Depends on

| Component | What is used | Where |
| --- | --- | --- |
| switchboard-at-home | joining, message metadata, notices, name rules | `Protocol.kt`, `Trunk.kt` (a Kotlin copy of `protocol.py` and `TrunkApp`), `TerminalViewModel.onNotice` |
| switchboard-at-home | memo pass-through and its 10-minute limit | `sendDueMemos` |
| sah-agents | an agent named `simon` that keeps memos and greets on connect | `MEMO_TO`, `sendDueMemos` |

Outside: `zenoh-kotlin-android` 1.9.0, Jetpack Compose, Android 11+.

## 4. Asks

None.

## 5. Inside

All in `app/src/main/java/io/github/danielayer/stttts/terminal/`.

| File | Role |
| --- | --- |
| `TerminalViewModel.kt` | the core: connection, session phases, memo sending, inbox, settings |
| `MainActivity.kt` | the screens: Talk/Connect, Memos, Messages |
| `Audio.kt` | `Mic` (20 ms frames, one stop flag per recording) and `Speaker` (a play queue) |
| `Outbox.kt` | the memo queue on disk: `<id>.pcm` files and `index.json`. A memo being recorded is `<id>.<recordedAt>.part` |
| `Trunk.kt`, `ZenohLink.kt`, `Protocol.kt` | this phone as a trunk app; the Zenoh wrapper; constants and keys |

- **Keep the guard in `listen()`:** it does nothing once the phase is off. `listen`, `pauseMic` and `endSession` share a lock. That is the fix for the mic staying on.
- **A `.part` file is a memo that was never finished.** `Outbox.recover()` queues them when the app starts, so call it before any recording.
- Turn state is touched only from the mic thread.
- Connection settings are saved only after a successful connect.
- Speech starts when the mic level crosses the threshold, with 300 ms kept from before.

## 6. Build, test, deliver

- Open the repo folder in Android Studio with its **embedded JDK**. If Studio's JDK is newer than 23, use 21: Gradle 8.10.2 can't run on 25. Then press Run.
- There are no automated tests. Claude's workspace has no Android SDK either, so **code arrives uncompiled** and the Studio build is its first check.
- When clearing the repo to unzip an update, keep `.git`, `.idea/`, `.gradle/` and `local.properties`.

## 7. Decisions

- **Zenoh stays on 1.9.0.** 1.10.1's native layer crashes when a message arrives. It works with a 1.10 router.
- **Memos always go to simon,** who holds them and asks, rather than routing them blindly.
- **A memo counts as sent only on `delivered`.**
- **Memos are written to disk as they're recorded,** so closing the app can't lose one.
- **A memo stops at 9 min 50 s, with a chime,** rather than rolling into a second one, so a forgotten recording ends. SaH cuts at 10 minutes.
- **The wait for `delivered` grows with the memo's length.** A fixed 60 s could resend a long memo while SaH was still transcribing it.
- **Silence is 2 s,** to match the trunk hub.
- **Its own repo, sharing no code with the trunk hub.** Only messages connect them, so `Protocol.kt` repeats what `protocol.py` defines, and the switchboard-at-home contract keeps the two in step.
- **The app ID and package keep their old name** (`io.github.danielayer.stttts.terminal`). Changing the ID would make it a new app, and settings and unsent memos would be lost.
- **One button:** tap opens a session, tap closes it, whatever it's doing.
- Studio's own files aren't committed, to keep the repo generic.

## 8. Backlog

- [ ] Compare `version` in the registration reply and say so if it differs.
- [ ] Notice when the trunk hub crashes. Only a clean `shutdown` notice disconnects the app today.
- [ ] Show when a context is paused.
- [ ] Keep waiting messages across an app restart.
- [ ] Background mode: a media session and a foreground microphone service.
- [ ] Button bindings (headset, volume keys).
- [ ] TLS and end-to-end encryption.
- [ ] Move past Zenoh 1.9.0 when a fixed release exists; that also clears the 16 KB page warning.
