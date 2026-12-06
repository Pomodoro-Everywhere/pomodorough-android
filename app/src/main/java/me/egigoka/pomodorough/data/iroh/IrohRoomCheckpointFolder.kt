package me.egigoka.pomodorough.data.iroh

import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.CoreCheckpointFoldedIds
import me.egigoka.pomodorough.data.CoreCheckpointResult
import me.egigoka.pomodorough.data.CoreProjectionBase
import me.egigoka.pomodorough.data.CoreProjectionDispatcher
import me.egigoka.pomodorough.data.CoreProjectionResult
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.StaleProjectionCheckpoint
import me.egigoka.pomodorough.data.TimerCommand
import me.egigoka.pomodorough.data.local.IrohOperationEntity
import me.egigoka.pomodorough.data.local.IrohRecordsDao
import me.egigoka.pomodorough.data.local.IrohRoomCheckpointsDao

internal data class RoomProjectionOutcome(
    val projection: CoreProjectionResult,
    val knownTasks: List<FocusTask>,
)

/**
 * R55-AV26: manages per-room projection checkpoints, once-per-process folded
 * chain verification, premise checking, incremental tail folding, and paged
 * genesis rebuilds backed by Core's `projection.checkpointDelta.v1` and
 * `projection.applyDelta.v1`.
 */
internal class IrohRoomCheckpointFolder(
    private val records: IrohRecordsDao,
    private val checkpoints: IrohRoomCheckpointsDao,
    private val coreProjection: CoreProjectionDispatcher,
) {
    private val verifiedCheckpoints = ConcurrentHashMap<String, String>()

    suspend fun loadVerifiedCheckpoint(roomId: String): IrohRoomCheckpoint? {
        val entity = checkpoints.irohRoomCheckpoint(roomId) ?: return null
        val decoded = decodeOrDiscard(roomId, entity) ?: return null
        if (verifiedCheckpoints[roomId] == decoded.verificationToken()) return decoded
        return if (verifyFoldedRows(roomId, decoded)) {
            verifiedCheckpoints[roomId] = decoded.verificationToken()
            decoded
        } else {
            discardCheckpoint(roomId)
            null
        }
    }

    suspend fun loadKeptRecords(
        roomId: String,
        keptKeys: List<IrohKeptOperationKey>,
    ): List<IrohOperationRecord>? {
        val result = ArrayList<IrohOperationRecord>(keptKeys.size)
        for (key in keptKeys) {
            val entity = records.irohOperation(roomId, key.domain, key.operationId) ?: return null
            result.add(entity.toIrohRecord().also(IrohOperationRecord::validate))
        }
        return result.sortedWith(IrohOperationRecord.canonicalComparator)
    }

    suspend fun loadTailRecordsBounded(
        roomId: String,
        frontier: IrohRoomFrontier,
        maxRows: Int = MaxDirectTailRows,
    ): List<IrohOperationRecord>? {
        val page = checkpoints.irohCanonicalTailPage(
            roomId, frontier.wallMs, frontier.counter, frontier.deviceId, frontier.operationId, maxRows + 1,
        )
        if (page.size > maxRows) return null
        return page.map { it.toIrohRecord().also(IrohOperationRecord::validate) }
    }

    fun canApplyTail(
        checkpoint: IrohRoomCheckpoint,
        keptRecords: List<IrohOperationRecord>,
        tailRecords: List<IrohOperationRecord>,
        effectiveSourceSelectedTaskId: String?,
    ): Boolean {
        if (keptRecords.size != checkpoint.keptKeys.size) return false
        if (tailRecords.any { checkpoint.frontier.compareRecord(it) <= 0 }) return false
        val hasSelection = keptRecords.any { it.domain == IrohDomain.selectedTask } ||
            tailRecords.any { it.domain == IrohDomain.selectedTask }
        if (!hasSelection && !checkpoint.foldedSelectedTask &&
            effectiveSourceSelectedTaskId != checkpoint.sourceSelectedTaskId
        ) return false
        val historyKeys = IrohRoomCheckpointCodec.historyKeys(checkpoint.base)
        return tailSatisfiesPremises(
            tailRecords = tailRecords,
            latestFoldedOccurredAt = checkpoint.latestFoldedOccurredAt,
            canonicalTimerId = checkpoint.base.canonicalTimer?.id,
            foldedTimerIds = checkpoint.foldedTimerIds,
            historyKeys = historyKeys,
        )
    }

    suspend fun maybeFoldTail(
        roomId: String,
        genesisRecord: IrohOperationRecord,
        genesis: IrohGenesis,
        effectiveSourceSelectedTaskId: String?,
        now: Instant,
    ) {
        val existing = loadVerifiedCheckpoint(roomId)
        if (existing == null) {
            val nonGenesisCount = records.irohOperationCount(roomId) - 1
            if (nonGenesisCount > FoldThreshold) {
                rebuildAndProject(
                    roomId, genesisRecord, genesis, effectiveSourceSelectedTaskId, emptyList(), now,
                    persistCheckpoint = true,
                )
            }
            return
        }
        var current: IrohRoomCheckpoint = existing
        repeat(MaxFoldsPerCall) {
            val tailCount = checkpoints.irohCanonicalTailCount(
                roomId, current.frontier.wallMs, current.frontier.counter,
                current.frontier.deviceId, current.frontier.operationId,
            )
            if (tailCount <= FoldThreshold) return
            if (tailCount > MaxDirectTailRows) {
                rebuildAndProject(
                    roomId, genesisRecord, genesis, effectiveSourceSelectedTaskId, emptyList(), now,
                    persistCheckpoint = true,
                )
                return
            }
            current = foldTailOnce(roomId, current, now) ?: return
        }
    }

    suspend fun rebuildAndProject(
        roomId: String,
        genesisRecord: IrohOperationRecord,
        genesis: IrohGenesis,
        effectiveSourceSelectedTaskId: String?,
        pendingRecords: List<IrohOperationRecord>,
        now: Instant,
        persistCheckpoint: Boolean,
    ): RoomProjectionOutcome {
        val suffix = scanSuffixMetadata(roomId, pendingRecords)
        val state = FoldState.fromGenesis(
            roomId, genesisRecord, genesis, effectiveSourceSelectedTaskId,
            persisting = persistCheckpoint && pendingRecords.isEmpty(),
        )
        streamMergedRecords(roomId, pendingRecords) { indexed ->
            state.working += indexed
            if (state.working.size >= state.foldWindow && indexed.index + 1 < suffix.totalCount) {
                tryAdvanceFold(state, suffix, now)
            }
        }
        if (persistCheckpoint && pendingRecords.isEmpty() && state.working.size > FoldThreshold) {
            tryAdvanceFold(state, suffix, now)
        }
        if (persistCheckpoint && pendingRecords.isEmpty() && state.checkpoint != null) {
            saveVerifiedCheckpoint(roomId, checkNotNull(state.checkpoint))
        }
        return finishProjection(state, genesisRecord, genesis, now)
    }

    private suspend fun foldTailOnce(
        roomId: String,
        checkpoint: IrohRoomCheckpoint,
        now: Instant,
    ): IrohRoomCheckpoint? {
        val kept = loadKeptRecords(roomId, checkpoint.keptKeys) ?: return null
        val tail = loadTailRecordsBounded(roomId, checkpoint.frontier, MaxDirectTailRows) ?: return null
        if (tail.size <= FoldThreshold) return null
        var chunkSize = minOf(tail.size, IncrementalFoldChunk)
        while (true) {
            val folded = tryFoldTailChunk(roomId, checkpoint, kept, tail, chunkSize, now)
            if (folded != null) return folded
            if (chunkSize >= tail.size) return null
            chunkSize = minOf(chunkSize * 2, tail.size)
        }
    }

    private suspend fun tryFoldTailChunk(
        roomId: String,
        checkpoint: IrohRoomCheckpoint,
        kept: List<IrohOperationRecord>,
        tail: List<IrohOperationRecord>,
        chunkSize: Int,
        now: Instant,
    ): IrohRoomCheckpoint? {
        val chunk = (kept + tail.take(chunkSize)).sortedWith(IrohOperationRecord.canonicalComparator)
        val remainder = tail.drop(chunkSize)
        val pending = IrohRoomCheckpointCodec.pendingFromRecords(chunk)
        val folded = coreProjection.checkpoint(checkpoint.base, pending, now)
        val candidate = buildCandidate(checkpoint, chunk, folded) ?: return null
        val foldedKeys = foldedKeySet(folded.folded)
        val fullRemainder = (chunk.filter { keyOf(it) !in foldedKeys &&
            candidate.frontier.compareRecord(it) > 0 } + remainder)
            .sortedWith(IrohOperationRecord.canonicalComparator)
        val historyKeys = IrohRoomCheckpointCodec.historyKeys(candidate.base)
        if (!tailSatisfiesPremises(
                fullRemainder, candidate.latestFoldedOccurredAt,
                candidate.base.canonicalTimer?.id, candidate.foldedTimerIds, historyKeys,
            )
        ) return null
        val finalized = finalizeChainDigest(roomId, checkpoint, candidate, folded.folded)
        saveVerifiedCheckpoint(roomId, finalized)
        return finalized
    }

    private suspend fun finalizeChainDigest(
        roomId: String,
        previous: IrohRoomCheckpoint,
        candidate: IrohRoomCheckpoint,
        foldedIds: CoreCheckpointFoldedIds,
    ): IrohRoomCheckpoint {
        val foldedSet = foldedKeySet(foldedIds)
        val foldedPrevKept = previous.keptKeys.any { it in foldedSet }
        if (!foldedPrevKept) return candidate
        val recomputed = recomputeChainUpToFrontier(roomId, candidate.frontier, candidate.keptKeys.toSet())
        return candidate.copy(foldedCount = recomputed.first, foldedChainDigest = recomputed.second)
    }

    private suspend fun recomputeChainUpToFrontier(
        roomId: String,
        frontier: IrohRoomFrontier,
        keptSet: Set<IrohKeptOperationKey>,
    ): Pair<Int, String> {
        var count = 0
        var digest = IrohRoomCheckpointCodec.InitialChainDigestHex
        streamPersistedRecords(roomId) { entity ->
            if (frontier.compareEntity(entity) > 0) return@streamPersistedRecords false
            val record = entity.toIrohRecord().also(IrohOperationRecord::validate)
            if (keyOf(record) !in keptSet) {
                count += 1
                digest = IrohRoomCheckpointCodec.advanceChainDigest(digest, listOf(record))
            }
            true
        }
        return count to digest
    }

    private suspend fun verifyFoldedRows(roomId: String, checkpoint: IrohRoomCheckpoint): Boolean {
        val keptSet = checkpoint.keptKeys.toSet()
        val seenKept = HashSet<IrohKeptOperationKey>(keptSet.size)
        var count = 0
        var digest = IrohRoomCheckpointCodec.InitialChainDigestHex
        try {
            streamPersistedRecords(roomId) { entity ->
                if (checkpoint.frontier.compareEntity(entity) > 0) return@streamPersistedRecords false
                val record = entity.toIrohRecord().also(IrohOperationRecord::validate)
                val key = keyOf(record)
                if (key in keptSet) {
                    seenKept.add(key)
                } else {
                    count += 1
                    digest = IrohRoomCheckpointCodec.advanceChainDigest(digest, listOf(record))
                }
                true
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            discardCheckpoint(roomId)
            throw error
        }
        return seenKept == keptSet && count == checkpoint.foldedCount && digest == checkpoint.foldedChainDigest
    }

    private suspend fun decodeOrDiscard(
        roomId: String,
        entity: me.egigoka.pomodorough.data.local.IrohRoomCheckpointEntity,
    ): IrohRoomCheckpoint? = try {
        IrohRoomCheckpointCodec.decode(entity)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        discardCheckpoint(roomId)
        // Fixed message without chaining decode exceptions so raw JSON titles never reach reports (F1).
        CrashReporter.report(StaleProjectionCheckpoint("stored room projection checkpoint does not decode"))
        null
    }

    private suspend fun saveVerifiedCheckpoint(roomId: String, checkpoint: IrohRoomCheckpoint) {
        checkpoints.upsertIrohRoomCheckpoint(IrohRoomCheckpointCodec.encode(checkpoint))
        verifiedCheckpoints[roomId] = checkpoint.verificationToken()
    }

    private suspend fun discardCheckpoint(roomId: String) {
        verifiedCheckpoints.remove(roomId)
        checkpoints.deleteIrohRoomCheckpoint(roomId)
    }

    private suspend fun scanSuffixMetadata(
        roomId: String,
        pendingRecords: List<IrohOperationRecord>,
    ): SuffixMetadata {
        val lastTimerUse = HashMap<String, Int>()
        val timedEntries = ArrayList<Pair<Int, Instant>>()
        var count = 0
        streamMergedRecords(roomId, pendingRecords) { indexed ->
            count = indexed.index + 1
            val record = indexed.record
            if (record.domain == IrohDomain.timer) {
                val cmd = record.decodeOperation<TimerCommand>()
                lastTimerUse[cmd.timerId] = indexed.index
                timedEntries.add(indexed.index to Instant.parse(cmd.occurredAt))
            } else if (record.domain == IrohDomain.task) {
                timedEntries.add(indexed.index to checkNotNull(IrohRoomCheckpointCodec.recordOccurredAt(record)))
            }
        }
        return SuffixMetadata.build(count, lastTimerUse, timedEntries)
    }

    private suspend fun tryAdvanceFold(state: FoldState, suffix: SuffixMetadata, now: Instant) {
        val chunkIndexed = (state.kept + state.working).sortedBy(IndexedRecord::index)
        val chunkRecords = chunkIndexed.map(IndexedRecord::record)
        val pending = IrohRoomCheckpointCodec.pendingFromRecords(chunkRecords)
        val result = coreProjection.checkpoint(state.base, pending, now)
        val foldedSet = foldedKeySet(result.folded)
        if (foldedSet.isEmpty()) {
            state.foldWindow = minOf(state.foldWindow * 2, MaxRebuildFoldWindow)
            return
        }
        val foldedIndexed = chunkIndexed.filter { keyOf(it.record) in foldedSet }
        val maxFoldedIndex = foldedIndexed.maxOf(IndexedRecord::index)
        val newLatest = maxOccurredAt(state.latestFoldedOccurredAt, foldedIndexed.map(IndexedRecord::record))
        val suffixMin = suffix.minOccurredAtFrom(maxFoldedIndex + 1)
        if (newLatest != null && suffixMin != null && newLatest > suffixMin) {
            state.foldWindow = minOf(state.foldWindow * 2, MaxRebuildFoldWindow)
            return
        }
        val foldedTimerIds = updatedFoldedTimerIds(state, foldedIndexed.map(IndexedRecord::record), result.checkpoint)
        val canonicalId = result.checkpoint.canonicalTimer?.id
        val allHistoryKeys = IrohRoomCheckpointCodec.historyKeys(result.checkpoint)
        val violatesP2 = (foldedTimerIds + allHistoryKeys).any { tid ->
            tid != canonicalId && (suffix.lastTimerUse[tid] ?: -1) > maxFoldedIndex
        }
        if (violatesP2) {
            state.foldWindow = minOf(state.foldWindow * 2, MaxRebuildFoldWindow)
            return
        }
        applyAcceptedFold(state, chunkIndexed, foldedIndexed, foldedSet, result, newLatest, foldedTimerIds)
    }

    private suspend fun applyAcceptedFold(
        state: FoldState,
        chunkIndexed: List<IndexedRecord>,
        foldedIndexed: List<IndexedRecord>,
        foldedSet: Set<IrohKeptOperationKey>,
        result: CoreCheckpointResult,
        newLatest: Instant?,
        foldedTimerIds: Set<String>,
    ) {
        val foldedRecords = foldedIndexed.map(IndexedRecord::record)
        val commands = IrohRoomCheckpointCodec.pendingFromRecords(foldedRecords).commands
        val provenancedTimer = IrohRoomCheckpointCodec.applyTimerProvenance(
            timer = result.checkpoint.canonicalTimer,
            previousTimer = state.base.canonicalTimer,
            genesisDeviceId = if (state.foldedCount == 0) state.genesisDeviceId else null,
            genesisHistory = if (state.foldedCount == 0) state.genesisHistory else emptyList(),
            commands = commands,
        )
        val nextBase = result.checkpoint.copy(canonicalTimer = provenancedTimer)
        val frontier = IrohRoomFrontier.of(foldedRecords.last())
        val remaining = chunkIndexed.filter { keyOf(it.record) !in foldedSet }
        val newKept = remaining.filter { frontier.compareRecord(it.record) <= 0 }
        val newWorking = remaining.filter { frontier.compareRecord(it.record) > 0 }
        val foldedPrevKept = state.kept.any { keyOf(it.record) in foldedSet }
        val (nextCount, nextDigest) = if (!foldedPrevKept || !state.persisting) {
            (state.foldedCount + foldedRecords.size) to
                IrohRoomCheckpointCodec.advanceChainDigest(state.chainDigest, foldedRecords)
        } else {
            recomputeChainUpToFrontier(state.roomId, frontier, newKept.mapTo(HashSet()) { keyOf(it.record) })
        }
        state.recordFold(
            nextBase = nextBase,
            frontier = frontier,
            newLatest = newLatest,
            foldedTimerIds = foldedTimerIds,
            nextKnownTasks = IrohRoomCheckpointCodec.updateKnownTasks(state.knownTasks, foldedRecords),
            nextCount = nextCount,
            nextDigest = nextDigest,
            foldedSelected = foldedRecords.any { it.domain == IrohDomain.selectedTask },
            newKept = newKept,
            newWorking = newWorking,
        )
    }

    private fun finishProjection(
        state: FoldState,
        genesisRecord: IrohOperationRecord,
        genesis: IrohGenesis,
        now: Instant,
    ): RoomProjectionOutcome {
        val remaining = (state.kept + state.working).sortedBy(IndexedRecord::index).map(IndexedRecord::record)
        val pending = IrohRoomCheckpointCodec.pendingFromRecords(remaining)
        val raw = coreProjection.apply(state.base, pending, now)
        val provenanced = raw.copy(
            canonicalTimer = IrohRoomCheckpointCodec.applyTimerProvenance(
                timer = raw.canonicalTimer,
                previousTimer = state.base.canonicalTimer,
                genesisDeviceId = if (state.foldedCount == 0) genesisRecord.deviceId else null,
                genesisHistory = if (state.foldedCount == 0) genesis.history else emptyList(),
                commands = pending.commands,
            ),
        )
        val knownTasks = IrohRoomCheckpointCodec.updateKnownTasks(state.knownTasks, remaining)
        return RoomProjectionOutcome(provenanced, knownTasks)
    }

    private fun buildCandidate(
        previous: IrohRoomCheckpoint,
        chunk: List<IrohOperationRecord>,
        result: CoreCheckpointResult,
    ): IrohRoomCheckpoint? {
        val foldedSet = foldedKeySet(result.folded)
        if (foldedSet.isEmpty()) return null
        val foldedRecords = chunk.filter { keyOf(it) in foldedSet }
        val frontier = IrohRoomFrontier.of(foldedRecords.last())
        val commands = IrohRoomCheckpointCodec.pendingFromRecords(foldedRecords).commands
        val provenancedTimer = IrohRoomCheckpointCodec.applyTimerProvenance(
            timer = result.checkpoint.canonicalTimer,
            previousTimer = previous.base.canonicalTimer,
            genesisDeviceId = null,
            genesisHistory = emptyList(),
            commands = commands,
        )
        val nextBase = result.checkpoint.copy(canonicalTimer = provenancedTimer)
        val remainingInChunk = chunk.filter { keyOf(it) !in foldedSet }
        val newKept = remainingInChunk.filter { frontier.compareRecord(it) <= 0 }.map(::keyOf)
        val nextLatest = maxOccurredAt(previous.latestFoldedOccurredAt, foldedRecords)
        val nextTimerIds = extraFoldedTimerIds(
            previous.foldedTimerIds, previous.base.canonicalTimer?.id, foldedRecords, nextBase,
        )
        val nextKnownTasks = IrohRoomCheckpointCodec.updateKnownTasks(previous.knownTasks, foldedRecords)
        val nextDigest = IrohRoomCheckpointCodec.advanceChainDigest(previous.foldedChainDigest, foldedRecords)
        return IrohRoomCheckpoint(
            roomId = previous.roomId,
            base = nextBase,
            frontier = frontier,
            latestFoldedOccurredAt = nextLatest,
            foldedTimerIds = nextTimerIds,
            keptKeys = newKept,
            knownTasks = nextKnownTasks,
            foldedCount = previous.foldedCount + foldedRecords.size,
            foldedChainDigest = nextDigest,
            sourceSelectedTaskId = previous.sourceSelectedTaskId,
            foldedSelectedTask = previous.foldedSelectedTask ||
                foldedRecords.any { it.domain == IrohDomain.selectedTask },
        )
    }

    private suspend fun streamPersistedRecords(
        roomId: String,
        onEntity: suspend (IrohOperationEntity) -> Boolean,
    ) {
        var hasCursor = 0
        var wallMs = 0L
        var counter = 0L
        var deviceId = ""
        var operationId = ""
        var domain = ""
        while (true) {
            val page = checkpoints.irohCanonicalPage(
                roomId, hasCursor, wallMs, counter, deviceId, operationId, domain, PageSize,
            )
            if (page.isEmpty()) return
            for (entity in page) {
                if (!onEntity(entity)) return
            }
            val last = page.last()
            hasCursor = 1
            wallMs = last.hlcWallMs
            counter = last.hlcCounter
            deviceId = last.originDeviceId
            operationId = last.operationId
            domain = last.domain
        }
    }

    private suspend fun streamMergedRecords(
        roomId: String,
        pendingRecords: List<IrohOperationRecord>,
        onRecord: suspend (IndexedRecord) -> Unit,
    ) {
        val sortedPending = pendingRecords.sortedWith(IrohOperationRecord.canonicalComparator)
        var pendingIndex = 0
        var canonicalIndex = 0
        streamPersistedRecords(roomId) { entity ->
            val persisted = entity.toIrohRecord().also(IrohOperationRecord::validate)
            while (pendingIndex < sortedPending.size &&
                IrohOperationRecord.canonicalComparator.compare(sortedPending[pendingIndex], persisted) < 0
            ) {
                onRecord(IndexedRecord(canonicalIndex++, sortedPending[pendingIndex++]))
            }
            onRecord(IndexedRecord(canonicalIndex++, persisted))
            true
        }
        while (pendingIndex < sortedPending.size) {
            onRecord(IndexedRecord(canonicalIndex++, sortedPending[pendingIndex++]))
        }
    }

    private fun tailSatisfiesPremises(
        tailRecords: List<IrohOperationRecord>,
        latestFoldedOccurredAt: Instant?,
        canonicalTimerId: String?,
        foldedTimerIds: Set<String>,
        historyKeys: Set<String>,
    ): Boolean {
        for (record in tailRecords) {
            val occurredAt = IrohRoomCheckpointCodec.recordOccurredAt(record)
            if (occurredAt != null && latestFoldedOccurredAt != null && occurredAt < latestFoldedOccurredAt) {
                return false
            }
            if (record.domain == IrohDomain.timer) {
                val timerId = record.decodeOperation<TimerCommand>().timerId
                if (timerId != canonicalTimerId && (timerId in foldedTimerIds || timerId in historyKeys)) {
                    return false
                }
            }
        }
        return true
    }

    private fun updatedFoldedTimerIds(
        state: FoldState,
        foldedRecords: List<IrohOperationRecord>,
        nextBase: CoreProjectionBase,
    ): Set<String> = extraFoldedTimerIds(
        state.foldedTimerIds, state.base.canonicalTimer?.id, foldedRecords, nextBase,
    )

    private fun extraFoldedTimerIds(
        previousExtra: Set<String>,
        previousCanonicalTimerId: String?,
        foldedRecords: List<IrohOperationRecord>,
        nextBase: CoreProjectionBase,
    ): Set<String> {
        val nextHistoryKeys = IrohRoomCheckpointCodec.historyKeys(nextBase)
        return buildSet {
            previousExtra.forEach { if (it !in nextHistoryKeys) add(it) }
            if (previousCanonicalTimerId != null && previousCanonicalTimerId !in nextHistoryKeys) {
                add(previousCanonicalTimerId)
            }
            for (record in foldedRecords) {
                if (record.domain == IrohDomain.timer) {
                    val tid = record.decodeOperation<TimerCommand>().timerId
                    if (tid !in nextHistoryKeys) add(tid)
                }
            }
        }
    }

    private fun maxOccurredAt(initial: Instant?, records: List<IrohOperationRecord>): Instant? {
        var max = initial
        for (record in records) {
            val at = IrohRoomCheckpointCodec.recordOccurredAt(record) ?: continue
            if (max == null || at > max) max = at
        }
        return max
    }

    private fun foldedKeySet(ids: CoreCheckpointFoldedIds): Set<IrohKeptOperationKey> = buildSet {
        ids.commands.forEach { add(IrohKeptOperationKey(IrohDomain.timer.name, it)) }
        ids.taskOperations.forEach { add(IrohKeptOperationKey(IrohDomain.task.name, it)) }
        ids.durationOperations.forEach { add(IrohKeptOperationKey(IrohDomain.duration.name, it)) }
        ids.autoStartOperations.forEach { add(IrohKeptOperationKey(IrohDomain.autoStart.name, it)) }
        ids.selectedTaskOperations.forEach { add(IrohKeptOperationKey(IrohDomain.selectedTask.name, it)) }
    }

    private fun keyOf(record: IrohOperationRecord) = IrohKeptOperationKey(record.domain.name, record.id)

    private data class IndexedRecord(val index: Int, val record: IrohOperationRecord)

    private class SuffixMetadata(
        val totalCount: Int,
        val lastTimerUse: Map<String, Int>,
        private val timedIndices: IntArray,
        private val suffixMinInstants: Array<Instant>,
    ) {
        fun minOccurredAtFrom(startIndex: Int): Instant? {
            if (timedIndices.isEmpty() || startIndex >= totalCount) return null
            var lo = 0
            var hi = timedIndices.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (timedIndices[mid] < startIndex) lo = mid + 1 else hi = mid
            }
            return if (lo < suffixMinInstants.size) suffixMinInstants[lo] else null
        }

        companion object {
            fun build(
                totalCount: Int,
                lastTimerUse: Map<String, Int>,
                timedEntries: List<Pair<Int, Instant>>,
            ): SuffixMetadata {
                val indices = IntArray(timedEntries.size) { timedEntries[it].first }
                val mins = Array(timedEntries.size) { Instant.MAX }
                var running: Instant? = null
                for (i in timedEntries.indices.reversed()) {
                    val current = timedEntries[i].second
                    running = if (running == null || current < running) current else running
                    mins[i] = running
                }
                return SuffixMetadata(totalCount, lastTimerUse, indices, mins)
            }
        }
    }

    private class FoldState(
        val roomId: String,
        val genesisDeviceId: String,
        val genesisHistory: List<me.egigoka.pomodorough.data.HistoryItem>,
        val sourceSelectedTaskId: String?,
        val persisting: Boolean,
        var base: CoreProjectionBase,
        var foldedTimerIds: Set<String>,
        var knownTasks: List<FocusTask>,
    ) {
        var latestFoldedOccurredAt: Instant? = null
        var foldedCount: Int = 0
        var chainDigest: String = IrohRoomCheckpointCodec.InitialChainDigestHex
        var foldedSelectedTask: Boolean = false
        var kept: List<IndexedRecord> = emptyList()
        var working: MutableList<IndexedRecord> = mutableListOf()
        var foldWindow: Int = RebuildFoldChunkSize
        var checkpoint: IrohRoomCheckpoint? = null

        fun recordFold(
            nextBase: CoreProjectionBase,
            frontier: IrohRoomFrontier,
            newLatest: Instant?,
            foldedTimerIds: Set<String>,
            nextKnownTasks: List<FocusTask>,
            nextCount: Int,
            nextDigest: String,
            foldedSelected: Boolean,
            newKept: List<IndexedRecord>,
            newWorking: List<IndexedRecord>,
        ) {
            base = nextBase
            latestFoldedOccurredAt = newLatest
            this.foldedTimerIds = foldedTimerIds
            knownTasks = nextKnownTasks
            foldedCount = nextCount
            chainDigest = nextDigest
            foldedSelectedTask = foldedSelectedTask || foldedSelected
            kept = newKept
            working = newWorking.toMutableList()
            foldWindow = RebuildFoldChunkSize
            checkpoint = IrohRoomCheckpoint(
                roomId = roomId,
                base = nextBase,
                frontier = frontier,
                latestFoldedOccurredAt = newLatest,
                foldedTimerIds = foldedTimerIds,
                keptKeys = newKept.map { IrohKeptOperationKey(it.record.domain.name, it.record.id) },
                knownTasks = nextKnownTasks,
                foldedCount = nextCount,
                foldedChainDigest = nextDigest,
                sourceSelectedTaskId = sourceSelectedTaskId,
                foldedSelectedTask = foldedSelectedTask,
            )
        }

        companion object {
            fun fromGenesis(
                roomId: String,
                genesisRecord: IrohOperationRecord,
                genesis: IrohGenesis,
                effectiveSourceSelectedTaskId: String?,
                persisting: Boolean,
            ): FoldState {
                val base = CoreProjectionBase(
                    canonicalTimer = genesis.canonicalTimer,
                    history = genesis.history,
                    tasks = genesis.tasks,
                    durationsMs = genesis.durationsMs,
                    autoStartBreaks = genesis.autoStartBreaks,
                    selectedTaskId = effectiveSourceSelectedTaskId,
                )
                val initialTimerIds = buildSet {
                    genesis.canonicalTimer?.let { add(it.id) }
                }
                return FoldState(
                    roomId, genesisRecord.deviceId, genesis.history,
                    effectiveSourceSelectedTaskId, persisting, base, initialTimerIds, genesis.tasks,
                )
            }
        }
    }

    companion object {
        const val PageSize = 500
        const val FoldThreshold = 32
        const val IncrementalFoldChunk = 128
        const val RebuildFoldChunkSize = 500
        const val MaxDirectTailRows = 1_000
        const val MaxRebuildFoldWindow = 8_000
        const val MaxFoldsPerCall = 32
    }
}
