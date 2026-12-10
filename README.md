<div align="center">

<img src="web-prototype/icons/icon-192.png" width="96" height="96" alt="HealthBridge icon" />

# HealthBridge

**Move your Apple Health history to Google Health Connect, on your Android phone.
No account, no cloud, no duplicates.**

[![Android CI](https://github.com/justanotheraryan-code/health-sync/actions/workflows/android.yml/badge.svg)](https://github.com/justanotheraryan-code/health-sync/actions/workflows/android.yml)
&nbsp;`v1.1.0` · `Kotlin` · `Jetpack Compose` · `Health Connect` · `offline by design`

[**▶ Try the live prototype**](https://justanotheraryan-code.github.io/health-sync/) ·
[Changelog](CHANGELOG.md) · [Roadmap](ROADMAP.md) · [Android app](healthbridge-android/) · [PRD](healthbridge-prd.md)

</div>

---

## Why

If you track workouts on an iPhone or Apple Watch but use an Android phone day to day, your health
history is stuck on the iPhone. Existing bridges need subscriptions, a cloud middleman, or both.

HealthBridge does it on the phone instead:

1. **iPhone:** Health app → profile picture → **Export All Health Data**. This gives you a `.zip`.
2. Move the `.zip` to your Android phone.
3. **HealthBridge** reads it, shows exactly what's new, and writes **only the new records** to
   Health Connect. From there, Google Fit, Garmin Connect, and other Health Connect apps can read them.

Re-import next month and only that month's new records are written. Nothing is ever written twice.

## Screens

| Onboarding | Home | Import |
|---|---|---|
| ![Onboarding](docs/screenshots/01-onboarding.png) | ![Home](docs/screenshots/02-home.png) | ![Import validation](docs/screenshots/03-import-validation.png) |

| Processing | **Delta Review** | Writing |
|---|---|---|
| ![Processing](docs/screenshots/04-processing.png) | ![Delta Review](docs/screenshots/05-delta-review.png) | ![Writing](docs/screenshots/06-writing.png) |

| Nothing new | Settings |
|---|---|
| ![Nothing new](docs/screenshots/07-nothing-new.png) | ![Settings](docs/screenshots/08-settings.png) |

## Try it

| Option | How |
|---|---|
| **Web prototype** (any device) | Open **https://justanotheraryan-code.github.io/health-sync/** and choose *Add to Home Screen*. It runs offline, with the full flow and real dedup logic on sample data. |
| **Android debug APK** | Open the latest green [Android CI run](https://github.com/justanotheraryan-code/health-sync/actions/workflows/android.yml), download the `healthbridge-debug-apk` artifact, then `adb install -r app-debug.apk`. Needs Health Connect (built in on Android 14+, a Play Store app on Android 9–13). |
| **Build from source** | See [Development](#development). |

**Try the dedup in the prototype:** import `apple_health_export.zip` and write it. Import the
same file again and you get *"Nothing new to sync"*. Then import `export_2026-06-10.zip` and only
the 383 new records are offered.

## How it works

```
export.zip ─▶ Unzip ─▶ Stream-parse ─▶ Fingerprint dedup ─▶ Delta Review ─▶ Group ─▶ Write (batched) ─▶ Sync log
              (cache,   (XmlPull, no    (SHA-256 per         (you confirm;    (sleep → sessions,   (≤500 records,
              deleted    DOM)            sample, Room          nothing is       HR → series,         fingerprints saved
              after)                     ledger)               written yet)     else 1:1)            only after HC confirms)
```

**Two phases, one gate.** *Analyze* (unzip → parse → dedup) needs no Health Connect access and
writes nothing. *Write* starts only when you tap **Write to Health Connect**.

**Dedup you can trust.**
- Every Apple sample gets a SHA-256 fingerprint of `type + start + end + source`, plus the
  workout type for workouts. Values aren't included, so an edited sample doesn't count as new.
- A fingerprint is saved **only after Health Connect confirms the batch**. A crash or failed
  batch never marks unwritten data as synced, and failed batches can be retried on their own.
- Records repeated inside one export are written once.
- The fingerprint format is **frozen** and pinned by unit tests. Changing it would make every
  past record look new.

### Supported data

| Data | Apple type | Written to Health Connect as |
|---|---|---|
| Workouts | `HKWorkoutActivityType*` | `ExerciseSessionRecord` (type mapped: run, bike, swim, walk, yoga, HIIT, strength, other) |
| Steps | `StepCount` | `StepsRecord` |
| Heart rate | `HeartRate` | `HeartRateRecord` **series**: one per source per hour, ≤ 500 samples |
| Sleep | `SleepAnalysis` | `SleepSessionRecord` **with stages**: one per night (Core → Light, Deep, REM, Awake) |
| Active energy | `ActiveEnergyBurned` | `ActiveCaloriesBurnedRecord` |
| Resting heart rate | `RestingHeartRate` | `RestingHeartRateRecord` |
| VO₂ max | `VO2Max` | `Vo2MaxRecord` |

Each type can be turned off in Settings. Turned-off types are skipped while parsing, so they are
never fingerprinted or written.

## Privacy

- **No `INTERNET` permission.** The app has no way to send data off the phone.
- No accounts, analytics, crash SDKs, or telemetry.
- The extracted `export.xml` lives in the app's cache only while it's being parsed and is deleted
  afterwards, whether parsing succeeds or fails.
- The local database holds **hashes and dates only**, never your health values.
- HealthBridge only **writes** to Health Connect. It is not a health dashboard.

## Repository layout

```
health-sync/
├── healthbridge-android/          Native app (Kotlin, Compose, Room, Health Connect)
│   └── app/src/
│       ├── main/java/com/healthbridge/
│       │   ├── parser/            Streaming export.xml parser + data model
│       │   ├── fingerprint/       SHA-256 dedup engine + Room ledger
│       │   ├── healthconnect/     Grouping, mapping, batched writer, permissions
│       │   ├── sync/              Two-phase SyncEngine + sync log
│       │   └── ui/                8 Compose screens + design system
│       └── test/                  JVM unit tests
├── web-prototype/                 Installable PWA of all 8 screens (no build step)
├── docs/screenshots/
├── .github/workflows/android.yml  CI: unit tests + debug APK
├── healthbridge-prd.md            Product spec
├── CHANGELOG.md · ROADMAP.md
└── index.html                     GitHub Pages redirect → web-prototype/
```

## Development

**Requirements:** JDK 17, Android SDK 34, Gradle 8.2. Android Studio Hedgehog or newer bundles
all three.

```bash
cd healthbridge-android
gradle wrapper --gradle-version 8.2   # once: the wrapper JAR is not committed
./gradlew testDebugUnitTest           # fingerprint format, dedup, grouping, delta preview
./gradlew assembleDebug               # → app/build/outputs/apk/debug/app-debug.apk
```

Or open `healthbridge-android/` in Android Studio and run on a device or emulator with Health
Connect. Every push that touches the app is built and tested by
[CI](.github/workflows/android.yml), which also uploads the APK.

**Ground rules**
- Don't change `FingerprintEngine.fingerprint()` without a migration plan. `FingerprintEngineTest`
  will fail, and it should.
- Room schema changes need an explicit `Migration`. Destructive fallback is disabled on purpose,
  because a wiped ledger would duplicate the user's whole history.
- UI uses the shared components in `ui/components/HbComponents.kt` and the tokens in `ui/theme/`.
  The design language: deep navy surfaces, one teal accent `#00D4B8`, monospace for data, no
  shadows.

The web prototype has its own headless checks. See [web-prototype/README.md](web-prototype/README.md).

## Status & roadmap

**v1.1.0** is the first release that CI has compiled and tested. See the [changelog](CHANGELOG.md).
It still needs testing on a real device with a large real export. Next up, in ranked order, from
[ROADMAP.md](ROADMAP.md): streaming analyze for 200 MB+ exports, retry accounting, workout
calories and distance, GPS routes, and CSV export of the sync log.
