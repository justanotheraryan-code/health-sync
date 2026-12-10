package com.healthbridge.ui.delta

import com.healthbridge.parser.AppleHealthRecord
import com.healthbridge.parser.HealthDataType
import com.healthbridge.parser.SleepStage
import com.healthbridge.parser.WorkoutTypeMapper
import java.time.Duration
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Projects the REAL new records computed during analyze into the read-only rows shown when a
 * Delta Review type row is expanded (PRD US-03: "see exactly what will be written").
 *
 * Pure (no Android / Compose dependencies) so it is unit-testable on the JVM.
 */
object DeltaPreview {

    /** Rows rendered per type; the screen shows "+ N more" for the remainder. */
    const val ITEMS_PER_TYPE: Int = 20

    /**
     * Builds the preview map: for each type present in [records], its most recent [perType] records
     * (newest first) rendered as [DeltaItem]s.
     */
    fun build(
        records: List<AppleHealthRecord>,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        perType: Int = ITEMS_PER_TYPE,
    ): Map<HealthDataType, List<DeltaItem>> {
        val dateTime = DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm", locale).withZone(zone)
        val shortDate = DateTimeFormatter.ofPattern("MMM d", locale).withZone(zone)

        return records
            .groupBy { it.type }
            .mapValues { (_, ofType) ->
                ofType
                    .sortedByDescending { it.startDate }
                    .take(perType)
                    .map { item(it, dateTime, shortDate, locale) }
            }
    }

    private fun item(
        r: AppleHealthRecord,
        dateTime: DateTimeFormatter,
        shortDate: DateTimeFormatter,
        locale: Locale,
    ): DeltaItem = when (r.type) {
        HealthDataType.WORKOUT -> {
            val activity = r.workoutDetail?.activityType.orEmpty()
            val parts = listOfNotNull(
                formatDuration(Duration.between(r.startDate, r.endDate)),
                r.workoutDetail?.totalEnergyKcal?.let { "${formatInt(it, locale)} kcal" },
            )
            DeltaItem(
                title = if (activity.isBlank()) "Workout" else WorkoutTypeMapper.displayNameForApple(activity),
                subtitle = parts.joinToString(" · "),
                trailing = shortDate.format(r.startDate),
            )
        }

        HealthDataType.SLEEP -> DeltaItem(
            title = sleepLabel(r.categoryValue),
            subtitle = dateTime.format(r.startDate) + " · " + r.sourceName,
            trailing = formatDuration(Duration.between(r.startDate, r.endDate)),
        )

        else -> DeltaItem(
            title = dateTime.format(r.startDate),
            subtitle = r.sourceName,
            trailing = r.value?.let { formatValue(r.type, it, locale) } ?: "—",
        )
    }

    private fun formatValue(type: HealthDataType, v: Double, locale: Locale): String = when (type) {
        HealthDataType.STEPS -> "${formatInt(v, locale)} steps"
        HealthDataType.HEART_RATE, HealthDataType.RESTING_HEART_RATE -> "${formatInt(v, locale)} bpm"
        HealthDataType.ACTIVE_ENERGY -> "${formatInt(v, locale)} kcal"
        HealthDataType.VO2_MAX -> String.format(locale, "%.1f ml/kg·min", v)
        HealthDataType.WORKOUT, HealthDataType.SLEEP -> formatInt(v, locale)
    }

    /** Human label for an Apple `HKCategoryValueSleepAnalysis*` value. */
    internal fun sleepLabel(categoryValue: String?): String =
        when (SleepStage.fromApple(categoryValue)) {
            SleepStage.IN_BED -> "In bed"
            SleepStage.AWAKE -> "Awake"
            SleepStage.CORE -> "Core sleep"
            SleepStage.DEEP -> "Deep sleep"
            SleepStage.REM -> "REM sleep"
            SleepStage.ASLEEP -> "Asleep"
            SleepStage.UNKNOWN -> "Sleep"
        }

    private fun formatInt(v: Double, locale: Locale): String =
        String.format(locale, "%,d", v.roundToLong())

    /** "45 min", "1 hr 04 min", or "<1 min". */
    internal fun formatDuration(d: Duration): String {
        val totalMin = d.toMinutes()
        if (totalMin < 1) return "<1 min"
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h == 0L) "$m min" else String.format(Locale.US, "%d hr %02d min", h, m)
    }
}
