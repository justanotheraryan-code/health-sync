package com.healthbridge.fingerprint

import com.healthbridge.parser.AppleHealthRecord
import com.healthbridge.parser.HealthDataType
import com.healthbridge.parser.WorkoutDetail
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.Instant

/**
 * Pure-JVM tests for the dedup core. No Android or Room runtime is needed: the engine only talks
 * to the [FingerprintDao] interface, which is faked in memory here.
 */
class FingerprintEngineTest {

    /** In-memory stand-in for the Room DAO (UNIQUE hash + IGNORE-on-conflict semantics). */
    private class FakeDao : FingerprintDao {
        val rows = LinkedHashMap<String, FingerprintEntity>()
        override suspend fun insertAll(fingerprints: List<FingerprintEntity>) {
            fingerprints.forEach { rows.putIfAbsent(it.hash, it) }
        }
        override suspend fun existsByHash(hash: String): Int = if (hash in rows) 1 else 0
        override suspend fun count(): Int = rows.size
        override suspend fun allHashes(): List<String> = rows.keys.toList()
        override suspend fun clear() = rows.clear()
        override suspend fun countByType(): List<TypeCount> =
            rows.values.groupingBy { it.dataType }.eachCount().map { (t, n) -> TypeCount(t, n) }
    }

    private fun steps(
        start: String,
        end: String,
        source: String = "Watch",
        value: Double = 100.0,
    ) = AppleHealthRecord(
        type = HealthDataType.STEPS,
        startDate = Instant.parse(start),
        endDate = Instant.parse(end),
        sourceName = source,
        sourceVersion = null,
        value = value,
        unit = "count",
        device = null,
    )

    private fun workout(activity: String) = AppleHealthRecord(
        type = HealthDataType.WORKOUT,
        startDate = Instant.parse("2024-03-14T04:00:00Z"),
        endDate = Instant.parse("2024-03-14T04:30:00Z"),
        sourceName = "Watch",
        sourceVersion = null,
        value = null,
        unit = null,
        device = null,
        workoutDetail = WorkoutDetail(activityType = activity, totalEnergyKcal = null),
    )

    // ── Hash format is a persisted contract ───────────────────────────────────────────────────

    /**
     * Pins the exact payload format: fields joined by U+0000 (the workout subtype by a single space)
     * and SHA-256'd as UTF-8. If this fails,
     * the change would make every already-synced record look "new" and re-write the user's history
     * to Health Connect. Do NOT update the expected value without a fingerprint DB migration.
     */
    @Test
    fun fingerprint_format_isFrozen() {
        val engine = FingerprintEngine(FakeDao())
        val r = steps(
            start = "2024-03-14T04:12:07Z",
            end = "2024-03-14T04:13:07Z",
            source = "Aryan’s Apple Watch",
        )
        assertEquals(
            "9c414ad893dc96c8adf792727764d12ad34b35a54ce2045c631c09d2e6eacdbc",
            engine.fingerprint(r),
        )
    }

    @Test
    fun workout_fingerprint_includesActivitySubtype() {
        val engine = FingerprintEngine(FakeDao())
        assertEquals(
            "9312f37ba2975a5ba6a21b936e41d25f7e98e89a38fa50b88eaffcd724ec5452",
            engine.fingerprint(workout("HKWorkoutActivityTypeRunning")),
        )
        assertNotEquals(
            engine.fingerprint(workout("HKWorkoutActivityTypeRunning")),
            engine.fingerprint(workout("HKWorkoutActivityTypeCycling")),
        )
    }

    @Test
    fun fingerprint_ignoresValue_soEditsAreNotNewRecords() {
        val engine = FingerprintEngine(FakeDao())
        val a = steps("2024-03-14T04:12:07Z", "2024-03-14T04:13:07Z", value = 100.0)
        val b = a.copy(value = 250.0)
        assertEquals(engine.fingerprint(a), engine.fingerprint(b))
    }

    // ── Delta computation ─────────────────────────────────────────────────────────────────────

    @Test
    fun duplicatesWithinOneExport_areWrittenOnce() = runBlocking {
        val engine = FingerprintEngine(FakeDao())
        val r = steps("2024-03-14T04:12:07Z", "2024-03-14T04:13:07Z")

        val (delta, newRecords) = engine.computeDeltaAndNew(
            records = listOf(r, r.copy(value = 999.0), r),
            enabled = setOf(HealthDataType.STEPS),
        )

        assertEquals(1, newRecords.size)
        assertEquals(1, delta.newTotal)
        assertEquals(2, delta.skippedTotal)
        assertEquals(3, delta.scannedTotal)
    }

    @Test
    fun reimport_afterPersist_isNothingNew() = runBlocking {
        val dao = FakeDao()
        val engine = FingerprintEngine(dao)
        val batch = listOf(
            steps("2024-03-14T04:12:07Z", "2024-03-14T04:13:07Z"),
            steps("2024-03-14T05:12:07Z", "2024-03-14T05:13:07Z"),
        )
        val enabled = setOf(HealthDataType.STEPS)

        val (_, firstNew) = engine.computeDeltaAndNew(batch, enabled)
        assertEquals(2, firstNew.size)
        engine.persist(firstNew.map { engine.fingerprint(it) to it })

        val (second, secondNew) = engine.computeDeltaAndNew(batch, enabled)
        assertEquals(0, secondNew.size)
        assertEquals(0, second.newTotal)
        assertEquals(2, second.skippedTotal)
    }

    @Test
    fun disabledTypes_areExcludedEntirely() = runBlocking {
        val engine = FingerprintEngine(FakeDao())
        val (delta, newRecords) = engine.computeDeltaAndNew(
            records = listOf(
                steps("2024-03-14T04:12:07Z", "2024-03-14T04:13:07Z"),
                workout("HKWorkoutActivityTypeRunning"),
            ),
            enabled = setOf(HealthDataType.WORKOUT),
        )
        assertEquals(listOf(HealthDataType.WORKOUT), newRecords.map { it.type })
        assertEquals(1, delta.scannedTotal)
        assertEquals(listOf(HealthDataType.WORKOUT), delta.rows.map { it.type })
    }
}
