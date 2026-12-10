package com.healthbridge.healthconnect

import com.healthbridge.parser.AppleHealthRecord
import com.healthbridge.parser.HealthDataType
import java.time.Duration
import java.time.Instant

/**
 * Decides which Apple samples become ONE Health Connect record.
 *
 * Apple exports are sample-oriented; Health Connect is session/series-oriented:
 *  - **Sleep**: since iOS 16 one night arrives as dozens of `SleepAnalysis` samples (InBed plus
 *    Core/Deep/REM/Awake). Writing each as its own `SleepSessionRecord` produced many overlapping
 *    sessions per night. Here, contiguous samples from the same source become one session; the
 *    mapper turns the members into that session's stages.
 *  - **Heart rate**: one `HeartRateRecord` per sample meant ~100k Health Connect records for a
 *    typical history. Samples from the same source + device are bucketed per hour into one
 *    series record (capped at [HR_MAX_SAMPLES]), which cuts the record count by roughly 100x.
 *  - Every other type stays one-to-one.
 *
 * Dedup is unaffected: fingerprints are still per Apple sample, and the writer commits the
 * fingerprints of EVERY member once the group's Health Connect record is confirmed written.
 *
 * Pure (no Android / Health Connect types) so the grouping rules are unit-testable on the JVM.
 */
object RecordGrouping {

    /** A gap longer than this between samples from one source starts a new sleep session. */
    val SLEEP_SESSION_GAP: Duration = Duration.ofHours(1)

    /** Heart-rate samples are grouped into series per this wall-clock bucket (UTC-aligned). */
    val HR_BUCKET: Duration = Duration.ofHours(1)

    /** Upper bound on samples in one heart-rate series record (keeps each IPC payload small). */
    const val HR_MAX_SAMPLES: Int = 500

    /**
     * Partitions [records] into write groups. Each returned group maps to exactly one Health
     * Connect record. Every input record appears in exactly one group. Groups are ordered by
     * their earliest member's start time (ties: type order), so the write order is deterministic.
     */
    fun plan(records: List<AppleHealthRecord>): List<List<AppleHealthRecord>> {
        val groups = ArrayList<List<AppleHealthRecord>>(records.size)
        val sleep = ArrayList<AppleHealthRecord>()
        val heartRate = ArrayList<AppleHealthRecord>()

        for (r in records) {
            when (r.type) {
                HealthDataType.SLEEP -> sleep += r
                HealthDataType.HEART_RATE -> heartRate += r
                else -> groups += listOf(r)
            }
        }
        groups += sleepSessions(sleep)
        groups += heartRateSeries(heartRate)

        return groups.sortedWith(
            compareBy<List<AppleHealthRecord>>({ g -> g.minOf { it.startDate } }, { it.first().type.ordinal })
        )
    }

    /**
     * Groups sleep samples into sessions: per source, sorted by start, a new session begins when
     * a sample starts more than [SLEEP_SESSION_GAP] after everything seen so far has ended.
     */
    fun sleepSessions(records: List<AppleHealthRecord>): List<List<AppleHealthRecord>> {
        val sessions = ArrayList<List<AppleHealthRecord>>()
        for ((_, ofSource) in records.groupBy { it.sourceName }) {
            var current = ArrayList<AppleHealthRecord>()
            var currentEnd: Instant? = null
            for (r in ofSource.sortedWith(compareBy({ it.startDate }, { it.endDate }))) {
                val end = currentEnd
                if (end != null && r.startDate.isAfter(end.plus(SLEEP_SESSION_GAP))) {
                    sessions += current
                    current = ArrayList()
                    currentEnd = null
                }
                current += r
                currentEnd = currentEnd?.let { maxOf(it, r.endDate) } ?: r.endDate
            }
            if (current.isNotEmpty()) sessions += current
        }
        return sessions
    }

    /**
     * Groups heart-rate samples into series: per (source, device, [HR_BUCKET]) sorted by time,
     * then split into chunks of at most [HR_MAX_SAMPLES].
     */
    fun heartRateSeries(records: List<AppleHealthRecord>): List<List<AppleHealthRecord>> {
        val bucketSeconds = HR_BUCKET.seconds
        return records
            .groupBy { Triple(it.sourceName, it.device, Math.floorDiv(it.startDate.epochSecond, bucketSeconds)) }
            .values
            .flatMap { bucket -> bucket.sortedBy { it.startDate }.chunked(HR_MAX_SAMPLES) }
    }
}
