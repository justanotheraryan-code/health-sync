# Roadmap

How the next versions were chosen: a full review of the code against the
[PRD](healthbridge-prd.md), ranked by **user impact**, **risk to the core promise**
("0 duplicates, faithful data"), and **effort** (S/M/L).

## Shipped in 1.1.0 (top 3)

| # | Item | Why it ranked here |
|---|------|--------------------|
| 1 | **CI build + unit tests** | The Android app had never been compiled. The first CI run found an APK-blocking resource bug. Nothing else can be trusted without this. |
| 2 | **Trustworthy Delta Review + single write** | The live app showed *sample* workouts as "what will be written" (US-03), and one tap could start two concurrent writes. |
| 3 | **Sleep stages + heart-rate series** | One night became ~30 overlapping sleep sessions, and heart rate was ~100k single-sample records. |

## Next up (ranked)

| Rank | Item | Impact | Effort | Notes |
|------|------|--------|--------|-------|
| 4 | **Streaming analyze for 200 MB+ exports** | High | L | Today the parsed export and the NEW-record list are held in memory, so mid-range phones can run out of memory (PRD target: a 5-year export in under 90 s). Plan: a two-pass stream (count and fingerprint, then re-stream to write), or spill the delta to a temp table. |
| 5 | **Retry accounting** | Med | S | After *Retry failed batches*, the Writing screen counts only the retried records. Accumulate across write and retry. |
| 6 | **Workout calories & distance** | Med | M | `WorkoutStatistics` energy is parsed but not written. Decide between `TotalCaloriesBurnedRecord` per session or relying on Apple's ActiveEnergy samples, without double-counting. |
| 7 | **GPS routes** (`WorkoutRoute` → `ExerciseRoute`) | Med | L | PRD v1.1. Resolve `<FileReference>` GPX files inside the ZIP. Needs the route-read permission flow. |
| 8 | **CSV export of the sync log** | Low | S | PRD v1.1. Use the SAF `CreateDocument` contract, no new permissions. |
| 9 | **Malformed-row reporting** | Low | S | Count rows dropped for bad dates and show the number in Delta Review. |
| 10 | **Localized number and date formats** | Low | S | Several screens hard-code `%,d` and 24 h times. |

## v2.0 (from the PRD)

- More data types: SpO₂, blood pressure, body weight, body-fat %.
- "Watch a folder" import prompts (no background sync).
- Garmin / Fitbit export parsers on the same dedup + write pipeline.
- Export/restore of the fingerprint ledger across devices.
