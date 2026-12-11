package org.freekode.tp2intervals.app.workout

import feign.FeignException
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.CopyOnceCalendarNote
import org.freekode.tp2intervals.domain.workout.SourceEventKey
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeParseException

@Service
class CopyOnceService(
    repositories: List<WorkoutRepository>,
    private val jdbc: JdbcTemplate,
) {
    private val repositories = repositories.associateBy { it.platform() }

    private data class Record(
        val state: String,
        val targetId: String?,
        val sourceDate: LocalDate?,
        val noteState: String?,
        val noteId: String?,
        val noteDate: LocalDate?,
        val noteDescription: String?,
    )
    private data class TargetRecord(val sourceId: String, val targetId: String, val state: String)
    private data class Action(val source: Workout, val target: Workout?)
    private data class TrackDate(val source: Workout, val targetId: String)
    private data class MoveNote(
        val source: Workout,
        val sourceDate: LocalDate,
        val targetId: String,
        val targetDate: LocalDate,
        val oldNote: CopyOnceCalendarNote?,
        val description: String,
    )
    private data class Plan(
        val sourceAccount: String,
        val targetAccount: String,
        val copies: List<Action>,
        val adoptions: List<Action>,
        val trackedDates: List<TrackDate>,
        val notes: List<MoveNote>,
        val matched: List<MatchedSyncWorkout>,
        val skipped: List<SkippedSyncWorkout>,
        val filteredOut: Int,
    ) {
        fun actions(request: CopyFromCalendarToCalendarRequest): List<SyncPlanAction> =
            (copies.map { action(request, it, SyncAction.ADD) } +
                adoptions.map { action(request, it, SyncAction.ADOPT) } +
                trackedDates.map {
                    SyncPlanAction(SyncAction.TRACK_COPY_ONCE_DATE, requireNotNull(it.source.date),
                        it.source.details.name, null, it.targetId, null, request.sourcePlatform,
                        it.source.details.externalData.idFor(request.sourcePlatform))
                } +
                notes.map {
                    SyncPlanAction(if (it.oldNote == null) SyncAction.CREATE_MOVE_NOTE else SyncAction.UPDATE_MOVE_NOTE,
                        requireNotNull(it.source.date), it.source.details.name, null, it.targetId, null,
                        request.sourcePlatform, it.source.details.externalData.idFor(request.sourcePlatform),
                        it.sourceDate, noteId = it.oldNote?.id, targetDate = it.targetDate,
                        previousNoteDate = it.oldNote?.date)
                })
                .sortedWith(compareBy({ it.date }, { it.action }, { it.sourceId }, { it.intervalsId }, { it.trainingPeaksId }))

        private fun action(request: CopyFromCalendarToCalendarRequest, action: Action, kind: SyncAction) = SyncPlanAction(
            kind, requireNotNull(action.source.date), action.source.details.name, null,
            action.target?.details?.externalData?.intervalsId,
            action.target?.details?.externalData?.trainingPeaksId,
            request.sourcePlatform, action.source.details.externalData.idFor(request.sourcePlatform),
            action.target?.date?.takeIf { it != action.source.date },
        )

        fun response(request: CopyFromCalendarToCalendarRequest) = CopyWorkoutsResponse(
            copied = copies.size,
            filteredOut = filteredOut,
            startDate = request.startDate,
            endDate = request.endDate,
            externalData = ExternalData.empty(),
            alreadySynced = matched.size,
            skipped = skipped.size,
            previewActions = actions(request),
            skippedWorkouts = skipped,
            matchedWorkouts = matched,
            adopted = adoptions.size,
            trackedDates = trackedDates.size,
            moveNotes = notes.size,
        )
    }

    fun preview(request: CopyFromCalendarToCalendarRequest): CopyWorkoutsResponse = prepare(request).response(request)

    fun defaultWindow(): CopyOnceDefaultWindow {
        val zone = repositories.getValue(Platform.INTERVALS).calendarTimeZone()
        val today = LocalDate.now(zone)
        return CopyOnceDefaultWindow(today.minusDays(14), today.plusDays(14), zone.id)
    }

    fun execute(request: CopyFromCalendarToCalendarRequest): CopyWorkoutsResponse {
        val plan = prepare(request)
        if (request.expectedActions == null || request.expectedActions != plan.actions(request)) {
            throw PlatformException(request.targetPlatform, "Copy once requires a current preview; preview again before syncing")
        }
        val sourceRepository = repositories.getValue(request.sourcePlatform)
        val targetRepository = repositories.getValue(request.targetPlatform)
        fun requireSameAccounts() {
            if (sourceRepository.calendarAccountId() != plan.sourceAccount ||
                targetRepository.calendarAccountId() != plan.targetAccount) {
                throw PlatformException(request.sourcePlatform, "A calendar account changed")
            }
        }
        for (action in plan.copies + plan.adoptions) {
            requireSameAccounts()
            val sourceId = requireNotNull(action.source.details.externalData.idFor(request.sourcePlatform))
            val key = arrayOf(request.sourcePlatform.name, plan.sourceAccount, sourceId, request.targetPlatform.name, plan.targetAccount)
            val claimed = jdbc.update(
                "INSERT OR IGNORE INTO copy_once_records " +
                    "(source_platform, source_account, source_id, target_platform, target_account, state, source_date) VALUES (?, ?, ?, ?, ?, 'PENDING', ?)",
                *key, requireNotNull(action.source.date).toString(),
            )
            if (claimed != 1) {
                throw PlatformException(request.sourcePlatform, "A copy-once operation is already recorded; preview again and review it")
            }
            try {
                requireSameAccounts()
                if (action.target != null) {
                    val targetDate = requireNotNull(action.target.date)
                    val targetId = action.target.details.externalData.idFor(request.targetPlatform)
                    val current = targetRepository.getWorkoutsForReconciliation(targetDate, targetDate)
                        .singleOrNull { it.details.externalData.idFor(request.targetPlatform) == targetId }
                    if (current == null || current.protectedFromTrainerRoadSync ||
                        !isClearMatch(request, plan.sourceAccount, sourceId, current, targetRepository)) {
                        throw PlatformException(request.targetPlatform, "The existing destination changed")
                    }
                }
                val targetId = action.target?.details?.externalData?.idFor(request.targetPlatform)
                    ?: targetRepository.createCopyOnceWorkout(request.sourcePlatform, withoutCopyMarkers(action.source))
                if ((targetId.toLongOrNull() ?: 0) <= 0) {
                    throw PlatformException(request.targetPlatform, "The destination event ID is invalid")
                }
                val stored = jdbc.update(
                    "UPDATE copy_once_records SET target_id = ? " +
                        "WHERE source_platform = ? AND source_account = ? AND source_id = ? AND target_platform = ? AND target_account = ? AND state = 'PENDING'",
                    targetId, *key,
                )
                if (stored != 1) throw PlatformException(request.sourcePlatform, "The pending destination ID could not be recorded")
                requireSameAccounts()
                if (request.allowCopyOnceSourceWrite) {
                    val marker = CopyOnceMarker(request.sourcePlatform, sourceId, request.targetPlatform, plan.targetAccount, targetId)
                    sourceRepository.appendCopyOnceMarker(action.source, marker)
                }
                val updated = jdbc.update(
                    "UPDATE copy_once_records SET state = 'CONFIRMED' " +
                        "WHERE source_platform = ? AND source_account = ? AND source_id = ? AND target_platform = ? AND target_account = ? AND state = 'PENDING' AND target_id = ?",
                    *key, targetId,
                )
                if (updated != 1) throw PlatformException(request.sourcePlatform, "The copy record could not be confirmed")
            } catch (e: FeignException) {
                throw PlatformException(request.targetPlatform, "The provider returned HTTP ${e.status()}; the copy is pending and must be reviewed before retrying")
            } catch (e: PlatformException) {
                throw PlatformException(e.platform, "${e.message}; the copy is pending and must be reviewed before retrying")
            }
        }
        for (action in plan.trackedDates) {
            requireSameAccounts()
            val sourceId = requireNotNull(action.source.details.externalData.idFor(request.sourcePlatform))
            val date = requireNotNull(action.source.date)
            if (sourceRepository.getWorkoutLocation(sourceId) != date) {
                throw PlatformException(request.sourcePlatform, "The source workout changed; preview again")
            }
            val key = arrayOf(request.sourcePlatform.name, plan.sourceAccount, sourceId, request.targetPlatform.name, plan.targetAccount)
            val updated = jdbc.update(
                "UPDATE copy_once_records SET source_date = ? WHERE source_platform = ? AND source_account = ? AND source_id = ? " +
                    "AND target_platform = ? AND target_account = ? AND state = 'CONFIRMED' AND target_id = ? AND source_date IS NULL",
                date.toString(), *key, action.targetId,
            )
            if (updated == 0) {
                val inserted = jdbc.update(
                    "INSERT OR IGNORE INTO copy_once_records " +
                        "(source_platform, source_account, source_id, target_platform, target_account, state, target_id, source_date) " +
                        "VALUES (?, ?, ?, ?, ?, 'CONFIRMED', ?, ?)",
                    *key, action.targetId, date.toString(),
                )
                if (inserted != 1) throw PlatformException(request.sourcePlatform, "The copy record changed; preview again")
            }
        }
        for (note in plan.notes) {
            requireSameAccounts()
            val sourceId = requireNotNull(note.source.details.externalData.idFor(request.sourcePlatform))
            val date = requireNotNull(note.source.date)
            if (sourceRepository.getWorkoutLocation(sourceId) != date ||
                targetRepository.getWorkoutLocation(note.targetId) != note.targetDate) {
                throw PlatformException(request.sourcePlatform, "A linked workout changed; preview again")
            }
            val externalId = noteExternalId(sourceId, note.targetId)
            if (note.oldNote != null && targetRepository.getCopyOnceNote(note.oldNote.id) != note.oldNote) {
                throw PlatformException(request.targetPlatform, "The existing move note changed; preview again")
            }
            val key = arrayOf(request.sourcePlatform.name, plan.sourceAccount, sourceId, request.targetPlatform.name, plan.targetAccount)
            val claimed = if (note.oldNote == null) {
                jdbc.update(
                    "UPDATE copy_once_records SET note_state = 'PENDING' WHERE source_platform = ? AND source_account = ? AND source_id = ? " +
                        "AND target_platform = ? AND target_account = ? AND state = 'CONFIRMED' AND target_id = ? AND source_date = ? AND note_state IS NULL AND note_id IS NULL",
                    *key, note.targetId, note.sourceDate.toString(),
                )
            } else {
                jdbc.update(
                    "UPDATE copy_once_records SET note_state = 'PENDING' WHERE source_platform = ? AND source_account = ? AND source_id = ? " +
                        "AND target_platform = ? AND target_account = ? AND state = 'CONFIRMED' AND target_id = ? AND source_date = ? AND note_state = 'CONFIRMED' AND note_id = ? AND note_date = ? AND note_description = ?",
                    *key, note.targetId, note.sourceDate.toString(), note.oldNote.id, note.oldNote.date.toString(), note.oldNote.description,
                )
            }
            if (claimed != 1) throw PlatformException(request.targetPlatform, "The move note record changed; preview again")
            try {
                requireSameAccounts()
                val noteId = if (note.oldNote == null) {
                    val id = targetRepository.createCopyOnceNote(date, MOVE_NOTE_NAME, note.description, externalId)
                    if ((id.toLongOrNull() ?: 0) <= 0) throw PlatformException(request.targetPlatform, "The move note ID is invalid")
                    val stored = jdbc.update(
                        "UPDATE copy_once_records SET note_id = ? WHERE source_platform = ? AND source_account = ? AND source_id = ? " +
                            "AND target_platform = ? AND target_account = ? AND note_state = 'PENDING' AND note_id IS NULL",
                        id, *key,
                    )
                    if (stored != 1) throw PlatformException(request.targetPlatform, "The pending move note ID could not be recorded")
                    id
                } else {
                    targetRepository.updateCopyOnceNote(note.oldNote.id, date, note.description)
                    note.oldNote.id
                }
                val expected = CopyOnceCalendarNote(noteId, date, MOVE_NOTE_NAME, note.description, externalId)
                if (targetRepository.getCopyOnceNote(noteId) != expected) {
                    throw PlatformException(request.targetPlatform, "Could not verify the move note")
                }
                val confirmed = jdbc.update(
                    "UPDATE copy_once_records SET note_state = 'CONFIRMED', note_date = ?, note_description = ? " +
                        "WHERE source_platform = ? AND source_account = ? AND source_id = ? AND target_platform = ? AND target_account = ? " +
                        "AND note_state = 'PENDING' AND note_id = ?",
                    date.toString(), note.description, *key, noteId,
                )
                if (confirmed != 1) throw PlatformException(request.targetPlatform, "The move note record could not be confirmed")
            } catch (e: FeignException) {
                throw PlatformException(request.targetPlatform, "The provider returned HTTP ${e.status()}; the move note is pending and must be reviewed before retrying")
            } catch (e: PlatformException) {
                throw PlatformException(e.platform, "${e.message}; the move note is pending and must be reviewed before retrying")
            }
        }
        return plan.response(request)
    }

    private fun withoutCopyMarkers(workout: Workout): Workout =
        workout.copy(details = workout.details.copy(description = CopyOnceMarker.withoutMarkers(workout.details.description)))

    private fun prepare(request: CopyFromCalendarToCalendarRequest): Plan {
        val sourceRepository = repositories.getValue(request.sourcePlatform)
        val targetRepository = repositories.getValue(request.targetPlatform)
        val sourceAccount = sourceRepository.calendarAccountId()
        val targetAccount = targetRepository.calendarAccountId()
        val tokenValue = Regex("^[A-Za-z0-9_-]+$")
        if (!tokenValue.matches(sourceAccount) || !tokenValue.matches(targetAccount)) {
            throw PlatformException(request.sourcePlatform, "Cannot identify both calendar accounts for copy once")
        }
        val source = if (request.sourcePlatform == Platform.INTERVALS) {
            sourceRepository.getWorkoutsForReconciliationSource(request.startDate, request.endDate, request.types)
        } else {
            sourceRepository.getWorkoutsForReconciliation(request.startDate, request.endDate)
        }
        if (source.any { it.date == null || it.date !in request.startDate..request.endDate ||
                (it.details.externalData.idFor(request.sourcePlatform)?.toLongOrNull() ?: 0) <= 0 }) {
            throw PlatformException(request.sourcePlatform, "A source workout has an invalid ID or date; nothing was changed")
        }
        val defaultTime = request.defaultStartTime?.takeIf { it.isNotBlank() }?.let {
            try {
                LocalTime.parse(it)
            } catch (e: DateTimeParseException) {
                throw PlatformException(request.targetPlatform, "Invalid default start time: $it")
            }
        }
        val targets = targetRepository.getWorkoutsForReconciliation(request.startDate, request.endDate)
        if (targets.any { it.date == null || it.date !in request.startDate..request.endDate }) {
            throw PlatformException(request.targetPlatform, "A destination workout is outside the requested range; nothing was changed")
        }
        val copies = mutableListOf<Action>()
        val adoptions = mutableListOf<Action>()
        val trackedDates = mutableListOf<TrackDate>()
        val notes = mutableListOf<MoveNote>()
        val matched = mutableListOf<MatchedSyncWorkout>()
        val skipped = mutableListOf<SkippedSyncWorkout>()
        val selected = source.filter { it.details.type in request.types }
        val sourceIds = source.groupBy { it.details.externalData.idFor(request.sourcePlatform) }
        val handledTargetIds = mutableSetOf<String>()
        fun skip(workout: Workout, reason: SkippedSyncReason, candidates: List<Workout> = emptyList(), recordedId: String? = null, outsideDate: LocalDate? = null, relatedDate: LocalDate? = null) {
            skipped.add(SkippedSyncWorkout(
                requireNotNull(workout.date), workout.details.name, null,
                (candidates.mapNotNull { it.details.externalData.intervalsId } +
                    listOfNotNull(recordedId.takeIf { request.targetPlatform == Platform.INTERVALS })).distinct(), reason,
                (candidates.mapNotNull { it.details.externalData.trainingPeaksId } +
                    listOfNotNull(recordedId.takeIf { request.targetPlatform == Platform.TRAINING_PEAKS })).distinct(),
                request.sourcePlatform, workout.details.externalData.idFor(request.sourcePlatform),
                outsideDate = outsideDate,
                relatedDate = relatedDate,
            ))
        }
        for (workout in selected) {
            val sourceId = requireNotNull(workout.details.externalData.idFor(request.sourcePlatform))
            if (sourceIds[sourceId]?.size != 1 || workout.protectedFromTrainerRoadSync) {
                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN)
                continue
            }
            val markers = CopyOnceMarker.parseDescription(workout.details.description)
            if (markers == null || markers.any { it.source != request.sourcePlatform || it.sourceId != sourceId }) {
                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN)
                continue
            }
            val relevant = markers.filter { it.target == request.targetPlatform && it.targetAccount == targetAccount }
            val record = findRecord(request, sourceAccount, sourceId, targetAccount)
            if (relevant.size > 1 || record?.state == "PENDING" ||
                (record != null && (record.state != "CONFIRMED" || (record.targetId?.toLongOrNull() ?: 0) <= 0 ||
                    (relevant.isNotEmpty() && relevant.single().targetId != record.targetId)))) {
                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN,
                    targets.filter { it.details.externalData.idFor(request.targetPlatform) == record?.targetId && record?.targetId != null },
                    record?.targetId)
                continue
            }
            val marker = relevant.singleOrNull() ?: record?.targetId?.let {
                CopyOnceMarker(request.sourcePlatform, sourceId, request.targetPlatform, targetAccount, it)
            }
            if (marker != null) {
                val destination = targets.filter { it.details.externalData.idFor(request.targetPlatform) == marker.targetId }
                handledTargetIds.add(marker.targetId)
                var targetDate: LocalDate? = null
                var locationVerified = false
                if (destination.size == 1) {
                    targetDate = destination.single().date
                    locationVerified = true
                    matched.add(MatchedSyncWorkout(requireNotNull(workout.date), workout.details.name, null, request.sourcePlatform, sourceId))
                } else if (destination.isEmpty()) {
                    try {
                        val date = targetRepository.getWorkoutLocation(marker.targetId)
                        targetDate = date
                        locationVerified = date != null && date !in request.startDate..request.endDate
                        when {
                            date == null -> skip(workout, SkippedSyncReason.COPY_ONCE_MISSING, recordedId = marker.targetId)
                            date !in request.startDate..request.endDate ->
                                skip(workout, SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW, recordedId = marker.targetId, outsideDate = date)
                            else -> skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = marker.targetId)
                        }
                    } catch (e: FeignException) {
                        skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = marker.targetId)
                    } catch (e: PlatformException) {
                        skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = marker.targetId)
                    }
                } else {
                    skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, destination, marker.targetId)
                }
                if (request.sourcePlatform == Platform.TRAINING_PEAKS && request.targetPlatform == Platform.INTERVALS) {
                    val date = requireNotNull(workout.date)
                    if (targetDate != null && targetDate != date && targetDate in request.startDate..request.endDate) {
                        skip(workout,
                            if (record?.sourceDate != null && record.sourceDate != date) SkippedSyncReason.COPY_ONCE_SOURCE_DATE_CHANGED
                            else SkippedSyncReason.COPY_ONCE_DATES_DIFFER,
                            recordedId = marker.targetId, relatedDate = targetDate)
                    }
                    if (request.copyOnceMoveNotes && locationVerified && record?.sourceDate == null) {
                        trackedDates.add(TrackDate(workout, marker.targetId))
                    } else if (request.copyOnceMoveNotes && locationVerified && record != null && targetDate != null) {
                        if (record.noteState != null && record.noteState != "CONFIRMED" ||
                            (record.noteState == null && (record.noteId != null || record.noteDate != null || record.noteDescription != null)) ||
                            (record.noteState == "CONFIRMED" && (record.noteId == null || record.noteDate == null || record.noteDescription == null))) {
                            skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN, recordedId = marker.targetId)
                        } else {
                            val sourceDate = requireNotNull(record.sourceDate)
                            val needsInitialNote = sourceDate != date && targetDate != date
                            if (needsInitialNote || record.noteState == "CONFIRMED") {
                                val description = moveNoteDescription(workout, sourceDate, marker.targetId, targetDate)
                                if (record.noteState == null) {
                                    notes.add(MoveNote(workout, sourceDate, marker.targetId, targetDate, null, description))
                                } else if (record.noteDate != date || record.noteDescription != description) {
                                    try {
                                        val current = targetRepository.getCopyOnceNote(requireNotNull(record.noteId))
                                        when {
                                            current == null || current.name != MOVE_NOTE_NAME ||
                                                current.externalId != noteExternalId(sourceId, marker.targetId) ||
                                                current.date != record.noteDate || current.description != record.noteDescription ->
                                                skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN, recordedId = marker.targetId)
                                            current.date !in request.startDate..request.endDate ->
                                                skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_OUTSIDE_WINDOW, recordedId = marker.targetId, outsideDate = current.date)
                                            else -> notes.add(MoveNote(workout, sourceDate, marker.targetId, targetDate, current, description))
                                        }
                                    } catch (e: FeignException) {
                                        skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN, recordedId = marker.targetId)
                                    } catch (e: PlatformException) {
                                        skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN, recordedId = marker.targetId)
                                    }
                                }
                            }
                        }
                    }
                }
                continue
            }
            val key = SourceEventKey.from(request.sourcePlatform, workout.details.externalData)
            val candidates = targets.filter { target ->
                val keyMatches = key != null && SourceEventKey.parse(target.intervalsExternalId) == key
                val notesContainId = sourceId in ExternalData.idsInDescription(request.sourcePlatform, target.details.description)
                val reverseLink = reverseMarkerMatches(request, sourceAccount, sourceId, target)
                val referencedDestination = workout.details.externalData.idFor(request.targetPlatform)?.let {
                    it == target.details.externalData.idFor(request.targetPlatform)
                } == true
                keyMatches || notesContainId || reverseLink || referencedDestination ||
                    target.details.externalData.idFor(request.sourcePlatform) == sourceId
            }
            handledTargetIds.addAll(candidates.mapNotNull { it.details.externalData.idFor(request.targetPlatform) })
            if (candidates.size > 1 || candidates.any {
                    it.protectedFromTrainerRoadSync || (it.details.externalData.idFor(request.targetPlatform)?.toLongOrNull() ?: 0) <= 0 ||
                        workout.details.externalData.hasConflictingTrainerRoadId(it.details.externalData) ||
                        workout.details.externalData.hasConflictingTrainerRoadActivityId(it.details.externalData) ||
                        !isClearMatch(request, sourceAccount, sourceId, it, targetRepository)
                }) {
                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, candidates)
            } else if (candidates.size == 1) {
                adoptions.add(Action(workout, candidates.single()))
            } else {
                val referencedId = workout.details.externalData.idFor(request.targetPlatform)
                if (referencedId != null) {
                    try {
                        val date = targetRepository.getWorkoutLocation(referencedId)
                        if (date != null && date !in request.startDate..request.endDate) {
                            skip(workout, SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW, recordedId = referencedId, outsideDate = date)
                        } else {
                            skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = referencedId)
                        }
                    } catch (e: FeignException) {
                        skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = referencedId)
                    } catch (e: PlatformException) {
                        skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = referencedId)
                    }
                } else {
                    copies.add(Action(workout.withStartTime(workout.startTime ?: defaultTime), null))
                }
            }
        }
        val targetRecords = jdbc.query(
            "SELECT source_id, target_id, state FROM copy_once_records WHERE source_platform = ? AND source_account = ? AND target_platform = ? AND target_account = ? AND target_id IS NOT NULL",
            { row, _ -> TargetRecord(row.getString("source_id"), row.getString("target_id"), row.getString("state")) },
            request.sourcePlatform.name, sourceAccount, request.targetPlatform.name, targetAccount,
        ).groupBy { it.targetId }
        for (target in targets) {
            val targetId = target.details.externalData.idFor(request.targetPlatform) ?: continue
            if (targetId in handledTargetIds) continue
            val records = targetRecords[targetId].orEmpty()
            val metadataId = target.details.externalData.idFor(request.sourcePlatform)
                ?.takeIf { targetRepository.hasExplicitSyncId(target, request.sourcePlatform) }
            val reverseIds = CopyOnceMarker.parseDescription(target.details.description)?.filter {
                it.source == request.targetPlatform && it.sourceId == targetId &&
                    it.target == request.sourcePlatform && it.targetAccount == sourceAccount
            }?.map { it.targetId }.orEmpty()
            val linkedIds = (records.map { it.sourceId } + listOfNotNull(metadataId) + reverseIds).distinct()
            if (linkedIds.size != 1 || records.any { it.state != "CONFIRMED" }) continue
            val sourceId = linkedIds.single()
            if (sourceId in sourceIds) continue
            val sourceDate = try {
                sourceRepository.getWorkoutLocation(sourceId)
            } catch (e: FeignException) {
                null
            } catch (e: PlatformException) {
                null
            }
            val reason = if (sourceDate != null && sourceDate !in request.startDate..request.endDate)
                SkippedSyncReason.COPY_ONCE_SOURCE_OUTSIDE_WINDOW else SkippedSyncReason.COPY_ONCE_UNCERTAIN
            skipped.add(SkippedSyncWorkout(
                sourceDate ?: requireNotNull(target.date), target.details.name, null,
                listOfNotNull(target.details.externalData.intervalsId), reason,
                listOfNotNull(target.details.externalData.trainingPeaksId),
                request.sourcePlatform, sourceId, outsideDate = sourceDate?.takeIf { reason == SkippedSyncReason.COPY_ONCE_SOURCE_OUTSIDE_WINDOW },
            ))
        }
        targetRepository.validateSyncedWorkouts(request.sourcePlatform, copies.map { withoutCopyMarkers(it.source) })
        return Plan(sourceAccount, targetAccount, copies, adoptions, trackedDates, notes, matched, skipped, source.size - selected.size)
    }

    data class CopyOnceDefaultWindow(val startDate: LocalDate, val endDate: LocalDate, val timezone: String)

    private fun findRecord(request: CopyFromCalendarToCalendarRequest, sourceAccount: String, sourceId: String, targetAccount: String): Record? {
        val records = jdbc.query(
            "SELECT state, target_id, source_date, note_state, note_id, note_date, note_description FROM copy_once_records WHERE source_platform = ? AND source_account = ? AND source_id = ? AND target_platform = ? AND target_account = ?",
            { row, _ -> Record(row.getString("state"), row.getString("target_id"),
                row.getString("source_date")?.let(LocalDate::parse), row.getString("note_state"), row.getString("note_id"),
                row.getString("note_date")?.let(LocalDate::parse), row.getString("note_description")) },
            request.sourcePlatform.name, sourceAccount, sourceId, request.targetPlatform.name, targetAccount,
        )
        return records.singleOrNull()
    }

    private fun noteExternalId(sourceId: String, targetId: String) = "tp2i-note:v1:tp:$sourceId:$targetId"

    private fun moveNoteDescription(workout: Workout, originalDate: LocalDate, targetId: String, targetDate: LocalDate): String =
        "TrainingPeaks workout: ${workout.details.name}\n" +
            "Recorded source date: $originalDate\n" +
            "Current source date: ${workout.date}\n" +
            "Existing Intervals.icu copy date: $targetDate\n" +
            "Copy once leaves the existing copy unchanged.\n" +
            "TrainingPeaks workout ID: ${workout.details.externalData.trainingPeaksId}\n" +
            "Intervals.icu event ID: $targetId"

    private companion object {
        const val MOVE_NOTE_NAME = "Copy once: source date changed"
    }

    private fun isClearMatch(
        request: CopyFromCalendarToCalendarRequest,
        sourceAccount: String,
        sourceId: String,
        target: Workout,
        repository: WorkoutRepository,
    ): Boolean {
        val describedIds = ExternalData.idsInDescription(request.sourcePlatform, target.details.description)
        val storedId = target.details.externalData.idFor(request.sourcePlatform)
        if (CopyOnceMarker.parseDescription(target.details.description) == null ||
            ExternalData.hasAmbiguousMetadata(target.details.description) ||
            (storedId != null && storedId != sourceId) || describedIds.any { it != sourceId }) return false
        return (storedId == sourceId && repository.hasExplicitSyncId(target, request.sourcePlatform)) ||
            reverseMarkerMatches(request, sourceAccount, sourceId, target)
    }

    private fun reverseMarkerMatches(
        request: CopyFromCalendarToCalendarRequest,
        sourceAccount: String,
        sourceId: String,
        target: Workout,
    ): Boolean {
        val targetId = target.details.externalData.idFor(request.targetPlatform) ?: return false
        val markers = CopyOnceMarker.parseDescription(target.details.description) ?: return false
        val matchingAccount = markers.filter {
            it.source == request.targetPlatform && it.sourceId == targetId &&
                it.target == request.sourcePlatform && it.targetAccount == sourceAccount
        }
        return matchingAccount.singleOrNull()?.targetId == sourceId
    }
}
