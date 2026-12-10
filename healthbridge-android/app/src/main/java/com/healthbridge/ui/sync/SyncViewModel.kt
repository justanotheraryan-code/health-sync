package com.healthbridge.ui.sync

import android.app.Application
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthbridge.parser.AppleHealthRecord
import com.healthbridge.parser.DeltaResult
import com.healthbridge.parser.HealthDataType
import com.healthbridge.parser.SyncSession
import com.healthbridge.sync.SyncEngine
import com.healthbridge.sync.SyncProgress
import com.healthbridge.ui.delta.DeltaItem
import com.healthbridge.ui.delta.DeltaPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SyncViewModel — owns the single [SyncEngine] for the whole import flow and the two-phase,
 * user-gated pipeline (Processing → Delta → Writing).
 *
 * TWO-PHASE GATING (PRD):
 *  - Phase 1 ([startAnalyze]) runs parse + dedupe and stops at [SyncProgress.DeltaReady]; the NEW
 *    records it computes are CACHED here ([newRecords]) — they cannot ride the pinned [SyncProgress]
 *    sealed type, and nav only carries the fileUri String.
 *  - The user confirms on the Delta screen; [confirmWrite] then runs phase 2 (Writing → Done) using
 *    the cached records.
 *
 * Because the Processing/Delta/Writing screens each get their own NavBackStackEntry, ALL THREE must
 * read the SAME instance of this VM (Activity-scoped — hoisted once in HealthBridgeApp and passed
 * down) so the cached records survive between them. See HealthBridgeApp wiring.
 *
 * The split runAnalyze/runWrite design (rather than one flow with a suspending gate) is deliberate:
 * nav tears down/rebuilds composables between Processing and Delta, which would cancel a suspended
 * collector. Splitting the phases survives that.
 *
 * AVAILABILITY: phase 1 needs NO Health Connect client (pure parse + dedupe), so the engine obtains
 * its [HealthConnectClient] LAZILY via a provider — analyze works even when Health Connect is unavailable, and the
 * client is only created when [confirmWrite] runs. Callers should gate [confirmWrite] on
 * `HealthConnectManager.isAvailable && hasAllPermissions()`.
 */
class SyncViewModel(app: Application) : AndroidViewModel(app) {

    // The engine itself is cheap to build; it is the HealthConnectClient that throws when the HC
    // SDK is unavailable. The engine only invokes this provider when the write phase first needs
    // its writer, so phase 1 (analyze) works on devices without Health Connect.
    private val engine: SyncEngine by lazy {
        SyncEngine(
            context = app,
            hcClientProvider = { HealthConnectClient.getOrCreate(app) },
        )
    }

    private val _progress = MutableStateFlow<SyncProgress?>(null)
    /** Latest engine emission across both phases. Starts null. */
    val progress: StateFlow<SyncProgress?> = _progress.asStateFlow()

    private val _delta = MutableStateFlow<DeltaResult?>(null)
    /** Set once phase 1 produces a [SyncProgress.DeltaReady]. Starts null. */
    val delta: StateFlow<DeltaResult?> = _delta.asStateFlow()

    private val _previewItems = MutableStateFlow<Map<HealthDataType, List<DeltaItem>>>(emptyMap())
    /**
     * Read-only preview rows of the REAL new records, per type (newest first), for the Delta
     * Review screen's expandable rows. Empty until phase 1 completes.
     */
    val previewItems: StateFlow<Map<HealthDataType, List<DeltaItem>>> = _previewItems.asStateFlow()

    // ── Cached handoff between phases (NOT passed through nav) ──────────────────────────────────
    private var newRecords: List<AppleHealthRecord> = emptyList()
    private var lastUri: Uri? = null
    private var enabledTypes: Set<HealthDataType> = emptySet()
    private var sourceFilename: String = "export.zip"
    private var startedAt: Long = 0L

    /** The in-flight phase-1 job, so Cancel / a new import can actually stop it. */
    private var analyzeJob: Job? = null

    /** The in-flight phase-2 job; guards against starting the same write twice. */
    private var writeJob: Job? = null

    /** Number of NEW records computed by phase 1 (for screens that show it). */
    val newRecordCount: Int get() = newRecords.size

    /**
     * Phase 1 — runs [SyncEngine.analyze] once: its progress callback streams live stage updates
     * (including the running "records scanned" count) into [progress] for the Processing UI, and
     * its result caches the concrete NEW records so phase 2 writes exactly what was analyzed.
     *
     * Idempotent on recompose: re-invoking with the same [uri] while a run is already in flight (or
     * completed) is a no-op, so a Processing recomposition won't restart the pipeline.
     */
    fun startAnalyze(uri: Uri, enabled: Set<HealthDataType>) {
        // Guard against recompose-triggered restarts of the same analyze — but DO allow re-running
        // the same file after a failure (otherwise a retry with the same pick would be a no-op).
        val current = _progress.value
        if (lastUri == uri && current != null && current !is SyncProgress.Failed) return

        // Never let two analyze passes race to publish into the same progress/records state.
        analyzeJob?.cancel()
        _progress.value = null
        _delta.value = null
        _previewItems.value = emptyMap()
        newRecords = emptyList()

        lastUri = uri
        enabledTypes = enabled

        analyzeJob = viewModelScope.launch {
            // Drive the analyze result (delta + records) from the suspend entry point; this also
            // gives us sourceFilename + startedAt for an honest cross-phase duration.
            try {
                val result = engine.analyze(uri, enabled) { p ->
                    // Hold DeltaReady back until the records are cached below: the Processing
                    // screen navigates to Delta on DeltaReady, and Delta must see a consistent VM.
                    // isActive: a just-cancelled pass must not publish a stale tick over a new one.
                    if (p !is SyncProgress.DeltaReady && isActive) _progress.value = p
                }
                newRecords = result.newRecords
                sourceFilename = result.sourceFilename
                startedAt = result.startedAt
                // Sorting up to ~100k records per type is CPU work: keep it off the main thread.
                _previewItems.value = withContext(Dispatchers.Default) {
                    DeltaPreview.build(result.newRecords)
                }
                _delta.value = result.delta
                _progress.value = SyncProgress.DeltaReady(result.delta)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _progress.value = SyncProgress.Failed(t.message ?: "Unknown import error")
            }
        }
    }

    /**
     * Stops an in-flight phase 1 (the Processing screen's Cancel). viewModelScope outlives the
     * screen, so popping the back stack alone would leave the unzip/parse running in the background.
     */
    fun cancelAnalyze() {
        analyzeJob?.cancel()
        analyzeJob = null
        _progress.value = null
        _delta.value = null
        _previewItems.value = emptyMap()
        newRecords = emptyList()
        lastUri = null
    }

    /** Alias of [startAnalyze] for callers that prefer the contract's named `start`. */
    fun start(uri: Uri, enabled: Set<HealthDataType>) = startAnalyze(uri, enabled)

    /**
     * Phase 2 — writes the cached NEW records to Health Connect, emitting Writing/Done/Failed into
     * [progress]. A no-op write (zero-delta) emits a Done(empty session) directly so the Delta
     * "Done" path still terminates cleanly.
     */
    fun confirmWrite() {
        // Idempotent: the Delta button AND the Writing screen's resume-after-process-death effect
        // can both call this. Two concurrent writes of the same records would double the inserts
        // and log the session twice, so only the first call (per analyzed delta) may start one.
        if (writeJob?.isActive == true) return
        when (_progress.value) {
            is SyncProgress.Writing, is SyncProgress.Done -> return
            else -> Unit
        }
        if (newRecords.isNotEmpty()) {
            // Publish synchronously so a caller racing this one already sees "writing".
            _progress.value = SyncProgress.Writing(written = 0, total = newRecords.size)
        }
        writeJob = viewModelScope.launch {
            val runStartedAt = if (startedAt != 0L) startedAt else System.currentTimeMillis()
            val skipped = _delta.value?.skippedTotal ?: 0

            if (newRecords.isEmpty()) {
                // Zero-delta: nothing to write and no Health Connect needed. Still record the run
                // in Sync History, then emit Done so Writing settles into success.
                val session = try {
                    engine.logNoChange(sourceFilename, runStartedAt, skipped)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Logging is best-effort here; never block the user on a history write.
                    SyncSession(
                        timestamp = runStartedAt,
                        sourceFilename = sourceFilename,
                        durationMs = 0L,
                        recordsWritten = emptyMap(),
                        recordsSkipped = skipped,
                        status = SyncEngine.STATUS_SUCCESS,
                    )
                }
                _progress.value = SyncProgress.Done(session)
                return@launch
            }

            engine.runWrite(
                newRecords = newRecords,
                sourceFilename = sourceFilename,
                startedAt = runStartedAt,
                enabled = enabledTypes,
                skippedCount = skipped,
            ).collect { _progress.value = it }
        }
    }

    /** Re-runs the write for failed batches (delegates to the writer's retry path). */
    fun retry() {
        if (writeJob?.isActive == true) return
        writeJob = viewModelScope.launch {
            engine.runRetry(
                sourceFilename = sourceFilename,
                startedAt = if (startedAt != 0L) startedAt else System.currentTimeMillis(),
            ).collect { _progress.value = it }
        }
    }

    /** Clears all state for a fresh import. */
    fun reset() {
        analyzeJob?.cancel()
        analyzeJob = null
        writeJob?.cancel()
        writeJob = null
        _progress.value = null
        _delta.value = null
        _previewItems.value = emptyMap()
        newRecords = emptyList()
        lastUri = null
        enabledTypes = emptySet()
        sourceFilename = "export.zip"
        startedAt = 0L
    }
}
