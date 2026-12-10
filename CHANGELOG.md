# Changelog

All notable changes to HealthBridge. Format based on [Keep a Changelog](https://keepachangelog.com/);
versions follow the Android app's `versionName`.

---

## [1.1.0] — 2026-12-10

The first release that is **built and tested by CI**. Before this, the Android module had
never been compiled anywhere. This release fixes the problems that surfaced, closes the
gaps between what the app showed and what it wrote, and makes sleep and heart rate data
land in Health Connect in the shape other apps expect.

### Highlights

- **Sleep looks right in Health Connect.** One night is now **one sleep session with stages**
  (Core → Light, Deep, REM, Awake). Before, every Apple stage sample became its own overlapping
  session, which meant ~30 broken "sleeps" per night.
- **~100× fewer heart-rate writes.** Heart-rate samples are written as hourly **series**
  (≤ 500 samples per record) instead of one record per sample.
- **Delta Review shows only real data.** The expandable rows list the actual records about to
  be written (newest first). The live app no longer shows sample workouts.
- **CI.** Every push builds the debug APK and runs the unit tests (GitHub Actions); the APK is
  attached to each run.

### Added

- `.github/workflows/android.yml`: JDK 17 + Gradle 8.2, `testDebugUnitTest`, `assembleDebug`,
  non-blocking `lintDebug`, APK and test-report artifacts.
- `RecordGrouping`: decides which Apple samples become one Health Connect record (sleep
  sessions, heart-rate series, everything else 1:1).
- `HealthConnectMapper.mapGroup`: builds `SleepSessionRecord` with non-overlapping stages and
  `HeartRateRecord` series. Out-of-range BPM samples are dropped instead of failing a batch.
  Multi-sample records get a content-hashed `clientRecordId`, so a retry upserts the record
  and a later import can never overwrite it.
- `SleepStage` model and `AppleHealthRecord.categoryValue`: the parser now keeps the sleep
  category value (`HKCategoryValueSleepAnalysis*`) it used to discard.
- `DeltaPreview`: projects the real new records into Delta Review rows (workout type, duration
  and kcal; steps, bpm, kcal and VO₂ values; sleep stage and duration).
- Delta Review **"This review has expired"** state, shown when the app is killed between scan
  and review, instead of falling back to sample numbers.
- Unit tests: `RecordGroupingTest`, `DeltaPreviewTest` (alongside `FingerprintEngineTest`).
- `CHANGELOG.md`, `ROADMAP.md`, and a rewritten `README.md`.

### Fixed

- **The APK could not be built.** `themes.xml` used `Theme.Material3.DayNight.NoActionBar`
  from the Material Components XML library, which this Compose-only app never depended on.
  It now uses the platform `android:Theme.Material.NoActionBar`.
- **Double write.** Tapping *Write to Health Connect* could start the write twice: once from the
  Delta button and again from the Writing screen's resume check. `confirmWrite()` is now
  idempotent, and `retry()` can't overlap a running write.
- Writer batches are now limited by **samples** (≤ 5,000) as well as records (≤ 500), so
  grouped series can't exceed the Binder transaction limit.

### Changed

- `versionCode` 1 → 2, `versionName` 1.0 → 1.1.0.
- Write progress and per-type tallies are counted in **source records**, so they match the
  numbers on Delta Review even when many samples become one Health Connect record.

### Unchanged on purpose

- **Fingerprints are still one per Apple sample, in the same frozen format.** Nothing that
  synced under 1.0.x shows up as new.

### Known limitations

- If one night spans two exports (an export taken mid-night), the second import writes the
  remaining stages as a separate session.
- The whole parsed export is still held in memory; very large (>200 MB XML) exports may need
  the streaming rework planned in [ROADMAP.md](ROADMAP.md).

---

## [1.0.1] — 2026-12-10 (`7a573e6`)

Correctness fixes to the 1.0 pipeline.

### Fixed

- Records repeated **within one export** are written once (all copies were counted as new).
- Removed `fallbackToDestructiveMigration()`: a schema bump could have silently wiped the dedup
  ledger and re-written the whole history as duplicates.
- `FingerprintEngine.kt` contained raw NUL bytes, so git and GitHub treated it as a binary file.
  They are now written as `'\u0000'` escapes; the hashes are byte-identical.
- Analyze no longer needs Health Connect (the client is created lazily, only for the write).
- The Processing screen shows the live "records scanned" counter from a single parse pass.
- Cancel on Processing really cancels the job; two analyze passes can no longer race.
- Processing failures show an error with a way back, instead of stalling forever.
- The writer rethrows `CancellationException` instead of marking batches as failed.
- Sync History records exact per-type written counts, skipped counts, and "nothing new" runs.

### Added

- `FingerprintEngineTest`, which pins the frozen fingerprint format with known hash values.

---

## [1.0.0] — 2026-06-12

- Interactive, installable PWA prototype of all 8 screens with real dedup logic.
- Native Kotlin/Compose app: streaming XML parser, Room fingerprint ledger, batched Health
  Connect writer, two-phase (analyze → confirm → write) sync flow, settings, and sync history.
- WCAG AA accessibility pass on the prototype; Android launcher icon.

[1.1.0]: https://github.com/justanotheraryan-code/health-sync/compare/7a573e6...main
[1.0.1]: https://github.com/justanotheraryan-code/health-sync/compare/6660e21...7a573e6
[1.0.0]: https://github.com/justanotheraryan-code/health-sync/commit/6660e21
