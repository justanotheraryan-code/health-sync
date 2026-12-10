package com.healthbridge.healthconnect

import com.healthbridge.parser.AppleHealthRecord
import com.healthbridge.parser.HealthDataType
import com.healthbridge.parser.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RecordGroupingTest {

    private fun rec(
        type: HealthDataType,
        start: String,
        end: String = start,
        source: String = "Watch",
        device: String? = null,
        value: Double? = null,
        category: String? = null,
    ) = AppleHealthRecord(
        type = type,
        startDate = Instant.parse(start),
        endDate = Instant.parse(end),
        sourceName = source,
        sourceVersion = null,
        value = value,
        unit = null,
        device = device,
        categoryValue = category,
    )

    private fun sleep(start: String, end: String, stage: String, source: String = "Watch") =
        rec(HealthDataType.SLEEP, start, end, source = source, category = "HKCategoryValueSleepAnalysis$stage")

    // ── Sleep ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun oneNightOfStageSamples_becomesOneSession() {
        val night = listOf(
            sleep("2024-03-13T22:00:00Z", "2024-03-14T06:00:00Z", "InBed"),
            sleep("2024-03-13T22:10:00Z", "2024-03-13T23:00:00Z", "AsleepCore"),
            sleep("2024-03-13T23:00:00Z", "2024-03-13T23:40:00Z", "AsleepDeep"),
            sleep("2024-03-13T23:40:00Z", "2024-03-13T23:45:00Z", "Awake"),
            sleep("2024-03-13T23:45:00Z", "2024-03-14T00:30:00Z", "AsleepREM"),
        )
        val groups = RecordGrouping.plan(night.shuffled())
        assertEquals(1, groups.size)
        assertEquals(5, groups.single().size)
    }

    @Test
    fun twoNights_areSeparateSessions() {
        val groups = RecordGrouping.sleepSessions(
            listOf(
                sleep("2024-03-13T22:00:00Z", "2024-03-14T06:00:00Z", "AsleepCore"),
                sleep("2024-03-14T22:00:00Z", "2024-03-15T06:00:00Z", "AsleepCore"),
            )
        )
        assertEquals(2, groups.size)
    }

    @Test
    fun shortGapWithinNight_staysOneSession() {
        val groups = RecordGrouping.sleepSessions(
            listOf(
                sleep("2024-03-13T22:00:00Z", "2024-03-14T01:00:00Z", "AsleepCore"),
                // 45 min awake-and-unrecorded gap (< SLEEP_SESSION_GAP)
                sleep("2024-03-14T01:45:00Z", "2024-03-14T06:00:00Z", "AsleepCore"),
            )
        )
        assertEquals(1, groups.size)
    }

    @Test
    fun differentSources_areNeverMerged() {
        val groups = RecordGrouping.sleepSessions(
            listOf(
                sleep("2024-03-13T22:00:00Z", "2024-03-14T06:00:00Z", "AsleepCore", source = "Watch"),
                sleep("2024-03-13T22:00:00Z", "2024-03-14T06:00:00Z", "InBed", source = "iPhone"),
            )
        )
        assertEquals(2, groups.size)
    }

    @Test
    fun sleepStage_parsesIdentifiersAndLegacyNumbers() {
        assertEquals(SleepStage.DEEP, SleepStage.fromApple("HKCategoryValueSleepAnalysisAsleepDeep"))
        assertEquals(SleepStage.ASLEEP, SleepStage.fromApple("HKCategoryValueSleepAnalysisAsleepUnspecified"))
        assertEquals(SleepStage.IN_BED, SleepStage.fromApple("0"))
        assertEquals(SleepStage.UNKNOWN, SleepStage.fromApple(null))
        assertTrue(SleepStage.REM.isAsleep)
    }

    // ── Heart rate ────────────────────────────────────────────────────────────────────────────

    @Test
    fun heartRate_isBucketedPerHourSourceAndDevice() {
        val samples = listOf(
            rec(HealthDataType.HEART_RATE, "2024-03-14T10:05:00Z", value = 60.0),
            rec(HealthDataType.HEART_RATE, "2024-03-14T10:55:00Z", value = 62.0),
            rec(HealthDataType.HEART_RATE, "2024-03-14T11:01:00Z", value = 64.0), // next hour
            rec(HealthDataType.HEART_RATE, "2024-03-14T10:30:00Z", value = 70.0, source = "Polar"),
        )
        val groups = RecordGrouping.heartRateSeries(samples)
        assertEquals(3, groups.size)
        assertEquals(listOf(1, 1, 2), groups.map { it.size }.sorted())
        val pair = groups.single { it.size == 2 }
        assertEquals(listOf(60.0, 62.0), pair.map { it.value })
    }

    @Test
    fun heartRate_seriesAreCappedAndSorted() {
        val base = Instant.parse("2024-03-14T10:00:00Z")
        val samples = (0 until RecordGrouping.HR_MAX_SAMPLES + 10).map {
            rec(HealthDataType.HEART_RATE, base.plusSeconds(it.toLong() * 5).toString(), value = 80.0)
        }.reversed()
        val groups = RecordGrouping.heartRateSeries(samples)
        assertEquals(listOf(RecordGrouping.HR_MAX_SAMPLES, 10), groups.map { it.size })
        groups.forEach { g -> assertEquals(g.sortedBy { it.startDate }, g) }
    }

    // ── Plan ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun plan_keepsOtherTypesOneToOne_andCoversEveryRecordOnce() {
        val records = listOf(
            rec(HealthDataType.STEPS, "2024-03-14T10:00:00Z", "2024-03-14T10:10:00Z", value = 500.0),
            rec(HealthDataType.STEPS, "2024-03-14T10:10:00Z", "2024-03-14T10:20:00Z", value = 400.0),
            rec(HealthDataType.HEART_RATE, "2024-03-14T10:05:00Z", value = 60.0),
            rec(HealthDataType.HEART_RATE, "2024-03-14T10:06:00Z", value = 61.0),
            sleep("2024-03-13T22:00:00Z", "2024-03-14T06:00:00Z", "AsleepCore"),
        )
        val groups = RecordGrouping.plan(records)
        assertEquals(4, groups.size) // 2 steps + 1 HR series + 1 sleep session
        assertEquals(records.toSet(), groups.flatten().toSet())
        assertEquals(records.size, groups.sumOf { it.size })
        // Ordered by earliest member: the sleep session (starts the night before) comes first.
        assertEquals(HealthDataType.SLEEP, groups.first().first().type)
    }
}
