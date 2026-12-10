package com.healthbridge.ui.delta

import com.healthbridge.parser.AppleHealthRecord
import com.healthbridge.parser.HealthDataType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class DeltaPreviewTest {

    private fun steps(start: String, value: Double) = AppleHealthRecord(
        type = HealthDataType.STEPS,
        startDate = Instant.parse(start),
        endDate = Instant.parse(start).plusSeconds(600),
        sourceName = "iPhone",
        sourceVersion = null,
        value = value,
        unit = "count",
        device = null,
    )

    @Test
    fun rowsAreRealRecords_newestFirst_andCapped() {
        val records = (1..30).map { day ->
            steps("2024-03-%02dT10:00:00Z".format(day), value = 1000.0 + day)
        }
        val preview = DeltaPreview.build(records, zone = ZoneOffset.UTC, locale = Locale.US, perType = 5)

        val rows = preview.getValue(HealthDataType.STEPS)
        assertEquals(5, rows.size)
        assertEquals("Mar 30, 2024 · 10:00", rows.first().title)
        assertEquals("1,030 steps", rows.first().trailing)
        assertEquals("iPhone", rows.first().subtitle)
    }

    @Test
    fun onlyTypesPresentInTheDeltaGetRows() {
        val preview = DeltaPreview.build(listOf(steps("2024-03-01T10:00:00Z", 10.0)))
        assertEquals(setOf(HealthDataType.STEPS), preview.keys)
    }

    @Test
    fun sleepRowsAreLabelledByStage() {
        assertEquals("Deep sleep", DeltaPreview.sleepLabel("HKCategoryValueSleepAnalysisAsleepDeep"))
        assertEquals("Sleep", DeltaPreview.sleepLabel(null))
    }

    @Test
    fun durationsAreCompact() {
        assertEquals("<1 min", DeltaPreview.formatDuration(Duration.ofSeconds(30)))
        assertEquals("45 min", DeltaPreview.formatDuration(Duration.ofMinutes(45)))
        assertEquals("1 hr 04 min", DeltaPreview.formatDuration(Duration.ofMinutes(64)))
    }
}
