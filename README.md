# anki-pebble-companion

The Android companion that bridges a Pebble watchapp to
[AnkiDroid](https://github.com/ankidroid/Anki-Android). It speaks
[PebbleKitAndroid2](https://github.com/pebble-dev/pebblekit-android) to the watch
and talks to AnkiDroid through its `FlashCardsContract` `ContentProvider`.

```
Pebble watchapp (C)  ⇄  [anki-pebble-companion]  ⇄  AnkiDroid (FlashCardsContract)
github.com/Wyoc/         (this repo, Kotlin)         ContentProvider
anki-pebble-watch
```

- Watch app: **[Wyoc/anki-pebble-watch](https://github.com/Wyoc/anki-pebble-watch)**
- De-risking spikes: [Wyoc/anki-pebble-spikes](https://github.com/Wyoc/anki-pebble-spikes)

## Why a companion exists

The Pebble JS sandbox can't reach Android `ContentProvider`s, so a native
Android app is mandatory to read AnkiDroid's collection and submit grades. This
app is the missing link: it receives deck/card requests from the watch, queries
AnkiDroid, and streams cards back; grades flow the other way.

## What it does

- **`AnkiRepository`** — AnkiDroid `ContentProvider` access: deck hierarchy with
  due counts, HTML-stripped card text, v3-safe grading (`answerCard` with a
  defensive try/catch + re-query), grade→ease mapping.
- **`AnkiPebbleListenerService`** — the PebbleKitAndroid2 bridge: a serialized
  single-thread worker that handles `REQUEST_DECKS` / `SELECT_DECK` /
  `REQUEST_NEXT` / `SUBMIT_GRADE`, chunking card text to fit the negotiated BLE
  buffer.
- **`MainActivity`** — preflight checks (AnkiDroid installed, permission granted,
  collection reachable).

## Build

```sh
./gradlew :app:assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17; AGP 8.9.1 / Kotlin 2.3.20 / Gradle 8.11.1; compileSdk/targetSdk
36, minSdk 24. The Android SDK location comes from a `local.properties` you
generate locally (`sdk.dir=...`); it is **not** committed (CI provides the SDK
via `ANDROID_SDK_ROOT`).

Install + grant the AnkiDroid permission:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.wyoc.ankipebble com.ichi2.anki.permission.READ_WRITE_DATABASE
```

The applicationId (`com.wyoc.ankipebble`) **must** match the `companionApp`
package declared in the watch's `package.json`, or PebbleKit message routing
fails.

## Attribution & license

This app is a **near-port of [AnkiDroid-Wear](https://github.com/ankidroid/Anki-Android-Wear)**
(its Wear data-layer listener service swapped for Pebble AppMessage), and it
integrates with **[AnkiDroid](https://github.com/ankidroid/Anki-Android)** via
its `FlashCardsContract`. Both upstreams are **GPL-3.0**, so this derivative is
also licensed **GPL-3.0**. See [LICENSE](LICENSE).

Copyright (C) 2026 Wyoc.

## CI

`.github/workflows/build.yml` builds the debug APK on every push and attaches it
to a GitHub Release on `v*` tags. (The debug APK is signed with the standard
Android debug key; release signing via secrets is a future option.)
