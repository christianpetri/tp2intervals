package org.freekode.tp2intervals.app.workout

import feign.FeignException
import org.freekode.tp2intervals.app.confguration.CopyOnceWindowSettings
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.CopyOnceCalendarNote
import org.freekode.tp2intervals.domain.workout.SourceEventKey
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.DateTimeException
import java.time.format.DateTimeParseException

class CopyOnceScheduleAccountChangedException(platform: Platform) :
    PlatformException(platform, "A calendar account changed; delete and recreate the scheduled job")

class CopyOnceSourceChangedException(platform: Platform) :
    PlatformException(platform, "A source workout moved or is no longer accessible; preview again")

class CopyOncePendingException(platform: Platform, message: String, val providerHttpStatus: Int? = null) :
    PlatformException(platform, message)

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
        val lastSourceDate: LocalDate?,
        val noteState: String?,
        val noteId: String?,
        val noteDate: LocalDate?,
        val noteDescription: String?,
        val notePreviousSourceDate: LocalDate?,
    )
    private data class TargetRecord(val sourceId: String, val targetId: String, val state: String)
    private data class Action(val source: Workout, val target: Workout?)
    private data class TrackDate(
        val source: Workout,
        val targetId: String,
        val targetDate: LocalDate,
        val record: Record?,
    )
    private data class MoveNote(
        val source: Workout,
        val sourceDate: LocalDate,
        val lastSourceDate: LocalDate,
        val targetId: String,
        val targetDate: LocalDate,
        val oldNote: CopyOnceCalendarNote?,
        val description: String,
        val notePreviousSourceDate: LocalDate?,
        val oldNotePreviousSourceDate: LocalDate?,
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
                    SyncPlanAction(
                        SyncAction.TRACK_COPY_ONCE_DATE,
                        requireNotNull(it.source.date),
                        it.source.details.name,
                        null,
                        it.targetId,
                        null,
                        request.sourcePlatform,
                        it.source.details.externalData.idFor(request.sourcePlatform),
                        previousDate = it.record?.lastSourceDate,
                        targetDate = it.targetDate,
                        recordsCopyOnceLink = it.record == null,
                    )
                } +
                notes.map {
                    SyncPlanAction(if (it.oldNote == null) SyncAction.CREATE_MOVE_NOTE else SyncAction.UPDATE_MOVE_NOTE,
                        requireNotNull(it.source.date), it.source.details.name, null, it.targetId, null,
                        request.sourcePlatform, it.source.details.externalData.idFor(request.sourcePlatform),
                        it.lastSourceDate, noteId = it.oldNote?.id, targetDate = it.targetDate,
                        previousNoteDate = it.oldNote?.date)
                })
                .map { it.copy(sourceAccount = sourceAccount, targetAccount = targetAccount) }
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

    data class ScheduledDay(val date: LocalDate, val timezone: String)
    data class ScheduledPreview(
        val response: CopyWorkoutsResponse,
        val sourceAccount: String,
        val targetAccount: String,
        val timezone: String,
    )

    fun preview(
        request: CopyFromCalendarToCalendarRequest,
        windowSettings: CopyOnceWindowSettings = CopyOnceWindowSettings(),
    ): CopyWorkoutsResponse = prepare(request, windowSettings).response(request)

    fun countPending(source: Platform, sourceAccount: String, target: Platform, targetAccount: String): Int =
        requireNotNull(jdbc.queryForObject(
            "SELECT COUNT(*) FROM copy_once_records WHERE source_platform = ? AND source_account = ? " +
                "AND target_platform = ? AND target_account = ? AND (state = 'PENDING' OR note_state = 'PENDING')",
            Int::class.java, source.name, sourceAccount, target.name, targetAccount,
        ))

    fun scheduledDay(overrideZone: ZoneId? = null): ScheduledDay {
        val zone = overrideZone ?: repositories.getValue(Platform.INTERVALS).calendarTimeZone()
        return ScheduledDay(LocalDate.now(zone), zone.id)
    }

    fun previewScheduled(
        request: CopyFromCalendarToCalendarRequest,
        timezone: String,
        windowSettings: CopyOnceWindowSettings = CopyOnceWindowSettings(),
    ): ScheduledPreview {
        val plan = prepare(request, windowSettings)
        return ScheduledPreview(plan.response(request), plan.sourceAccount, plan.targetAccount, timezone)
    }

    fun defaultWindow(): CopyOnceDefaultWindow {
        val zone = repositories.getValue(Platform.INTERVALS).calendarTimeZone()
        val today = LocalDate.now(zone)
        return CopyOnceDefaultWindow(today.minusDays(14), today.plusDays(14), zone.id)
    }

    fun execute(
        request: CopyFromCalendarToCalendarRequest,
        windowSettings: CopyOnceWindowSettings = CopyOnceWindowSettings(),
    ): CopyWorkoutsResponse = execute(request, null, null, windowSettings)

    fun executeScheduled(
        request: CopyFromCalendarToCalendarRequest,
        preview: ScheduledPreview,
        sourceAccount: String,
        targetAccount: String,
        windowSettings: CopyOnceWindowSettings = CopyOnceWindowSettings(),
    ): CopyWorkoutsResponse {
        if (preview.sourceAccount != sourceAccount || preview.targetAccount != targetAccount) {
            throw CopyOnceScheduleAccountChangedException(request.sourcePlatform)
        }
        return execute(
            request.copy(expectedActions = preview.response.previewActions),
            sourceAccount to targetAccount,
            ZoneId.of(preview.timezone),
            windowSettings,
        )
    }

    private fun execute(
        request: CopyFromCalendarToCalendarRequest,
        expectedAccounts: Pair<String, String>?,
        scheduledZone: ZoneId?,
        windowSettings: CopyOnceWindowSettings,
    ): CopyWorkoutsResponse {
        val plan = prepare(request, windowSettings)
        if (request.expectedActions == null || request.expectedActions != plan.actions(request)) {
            throw SyncPreviewConflictException(request.targetPlatform, "Copy once requires a current preview; preview again before syncing")
        }
        if (expectedAccounts != null && (plan.sourceAccount != expectedAccounts.first || plan.targetAccount != expectedAccounts.second)) {
            throw CopyOnceScheduleAccountChangedException(request.sourcePlatform)
        }
        val sourceRepository = repositories.getValue(request.sourcePlatform)
        val targetRepository = repositories.getValue(request.targetPlatform)
        fun requireSameAccounts() {
            if (sourceRepository.calendarAccountId() != plan.sourceAccount ||
                targetRepository.calendarAccountId() != plan.targetAccount) {
                if (expectedAccounts != null) throw CopyOnceScheduleAccountChangedException(request.sourcePlatform)
                throw PlatformException(request.sourcePlatform, "A calendar account changed")
            }
            if (scheduledZone != null && (request.startDate != request.endDate || request.startDate != LocalDate.now(scheduledZone))) {
                throw PlatformException(request.sourcePlatform, "The athlete's calendar day changed; the scheduled run stopped")
            }
        }
        requireSameAccounts()
        for (action in plan.copies + plan.adoptions) {
            requireSameAccounts()
            val sourceId = requireNotNull(action.source.details.externalData.idFor(request.sourcePlatform))
            if (sourceRepository.getWorkoutLocation(sourceId) != action.source.date) {
                throw CopyOnceSourceChangedException(request.sourcePlatform)
            }
            val key = arrayOf(request.sourcePlatform.name, plan.sourceAccount, sourceId, request.targetPlatform.name, plan.targetAccount)
            val claimed =
                jdbc.update(
                    "INSERT OR IGNORE INTO copy_once_records " +
                        "(source_platform, source_account, source_id, target_platform, target_account, state, source_date, last_source_date) VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?)",
                    *key,
                    requireNotNull(action.source.date).toString(),
                    action.source.date.toString(),
                )
            if (claimed != 1) {
                throw PlatformException(request.sourcePlatform, "A copy-once operation is already recorded; preview again and review it")
            }
            var writePlatform = request.targetPlatform
            var providerWriteStarted = false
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
                val targetId = action.target?.details?.externalData?.idFor(request.targetPlatform) ?: run {
                    providerWriteStarted = true
                    targetRepository.createCopyOnceWorkout(request.sourcePlatform, withoutCopyMarkers(action.source))
                }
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
                    writePlatform = request.sourcePlatform
                    providerWriteStarted = true
                    sourceRepository.appendCopyOnceMarker(action.source, marker)
                }
                val updated = jdbc.update(
                    "UPDATE copy_once_records SET state = 'CONFIRMED' " +
                        "WHERE source_platform = ? AND source_account = ? AND source_id = ? AND target_platform = ? AND target_account = ? AND state = 'PENDING' AND target_id = ?",
                    *key, targetId,
                )
                if (updated != 1) throw PlatformException(request.sourcePlatform, "The copy record could not be confirmed")
            } catch (e: Exception) {
                if (!providerWriteStarted) {
                    try {
                        val removed = jdbc.update(
                            "DELETE FROM copy_once_records WHERE source_platform = ? AND source_account = ? AND source_id = ? " +
                                "AND target_platform = ? AND target_account = ? AND state = 'PENDING'",
                            *key,
                        )
                        check(removed == 1) { "The unused copy claim could not be released" }
                    } catch (cleanupError: Exception) {
                        cleanupError.addSuppressed(e)
                        throw cleanupError
                    }
                    throw e
                }
                when (e) {
                    is FeignException -> throw CopyOncePendingException(writePlatform, "The provider returned HTTP ${e.status()}; the copy is pending and must be reviewed before retrying", e.status())
                    is PlatformException -> throw CopyOncePendingException(e.platform, "${e.message}; the copy is pending and must be reviewed before retrying")
                    else -> throw e
                }
            }
        }
        for (action in plan.trackedDates) {
            requireSameAccounts()
            val sourceId = requireNotNull(action.source.details.externalData.idFor(request.sourcePlatform))
            val date = requireNotNull(action.source.date)
            if (sourceRepository.getWorkoutLocation(sourceId) != date ||
                targetRepository.getWorkoutLocation(action.targetId) != action.targetDate) {
                throw PlatformException(request.sourcePlatform, "A linked workout changed; preview again")
            }
            val key = arrayOf(request.sourcePlatform.name, plan.sourceAccount, sourceId, request.targetPlatform.name, plan.targetAccount)
            if (action.record == null) {
                val currentSource =
                    sourceRepository
                        .getWorkoutsForReconciliation(date, date)
                        .singleOrNull { it.details.externalData.idFor(request.sourcePlatform) == sourceId }
                val currentTarget =
                    targetRepository
                        .getCopyOnceDestinationEvents(action.targetDate, action.targetDate)
                        .singleOrNull { it.id == action.targetId }
                val expectedMarker =
                    CopyOnceMarker(
                        request.sourcePlatform,
                        sourceId,
                        request.targetPlatform,
                        plan.targetAccount,
                        action.targetId,
                    )
                if (currentSource == null ||
                    currentSource.date != date ||
                    !hasMatchingSourceMarker(currentSource, expectedMarker) ||
                    currentTarget == null ||
                    currentTarget.date != action.targetDate ||
                    SourceEventKey.parse(currentTarget.externalId) !=
                    SourceEventKey.from(request.sourcePlatform, currentSource.details.externalData) ||
                    !hasConsistentSourceDescription(request.sourcePlatform, sourceId, currentTarget.description)
                ) {
                    throw PlatformException(request.targetPlatform, "The existing link changed; preview again")
                }
                requireSameAccounts()
            }
            val changed = if (action.record == null) {
                jdbc.update(
                    "INSERT OR IGNORE INTO copy_once_records " +
                        "(source_platform, source_account, source_id, target_platform, target_account, state, " +
                        "target_id, source_date, last_source_date) " +
                        "SELECT ?, ?, ?, ?, ?, 'CONFIRMED', ?, ?, ? WHERE NOT EXISTS " +
                        "(SELECT 1 FROM copy_once_records WHERE target_platform = ? AND target_account = ? AND target_id = ?)",
                    *key,
                    action.targetId,
                    date.toString(),
                    date.toString(),
                    request.targetPlatform.name,
                    plan.targetAccount,
                    action.targetId,
                )
            } else {
                jdbc.update(
                    "UPDATE copy_once_records SET source_date = COALESCE(source_date, ?), last_source_date = ? " +
                        "WHERE source_platform = ? AND source_account = ? AND source_id = ? AND target_platform = ? AND target_account = ? " +
                        "AND state = 'CONFIRMED' AND target_id = ? AND source_date IS ? AND last_source_date IS ? " +
                        "AND note_state IS ? AND note_id IS ? AND note_date IS ? AND note_description IS ? AND note_previous_source_date IS ?",
                    date.toString(), date.toString(), *key, action.targetId, action.record.sourceDate?.toString(),
                    action.record.lastSourceDate?.toString(), action.record.noteState, action.record.noteId,
                    action.record.noteDate?.toString(), action.record.noteDescription, action.record.notePreviousSourceDate?.toString(),
                )
            }
            if (changed != 1) throw PlatformException(request.sourcePlatform, "The copy record changed; preview again")
        }
        for (note in plan.notes) {
            requireSameAccounts()
            val sourceId = requireNotNull(note.source.details.externalData.idFor(request.sourcePlatform))
            val date = requireNotNull(note.source.date)
            if (sourceRepository.getWorkoutLocation(sourceId) != date ||
                targetRepository.getWorkoutLocation(note.targetId) != note.targetDate) {
                throw PlatformException(request.sourcePlatform, "A linked workout changed; preview again")
            }
            val description = "${note.description}\n$COPY_CHECKED_AT${Instant.now()}"
            val externalId = noteExternalId(sourceId, note.targetId)
            if (note.oldNote != null && targetRepository.getCopyOnceNote(note.oldNote.id) != note.oldNote) {
                throw PlatformException(request.targetPlatform, "The existing move note changed; preview again")
            }
            val key = arrayOf(request.sourcePlatform.name, plan.sourceAccount, sourceId, request.targetPlatform.name, plan.targetAccount)
            val claimed = if (note.oldNote == null) {
                jdbc.update(
                    "UPDATE copy_once_records SET note_state = 'PENDING' WHERE source_platform = ? AND source_account = ? AND source_id = ? " +
                        "AND target_platform = ? AND target_account = ? AND state = 'CONFIRMED' AND target_id = ? AND source_date = ? AND last_source_date = ? AND note_state IS NULL AND note_id IS NULL AND note_previous_source_date IS NULL",
                    *key, note.targetId, note.sourceDate.toString(), note.lastSourceDate.toString(),
                )
            } else {
                jdbc.update(
                    "UPDATE copy_once_records SET note_state = 'PENDING' WHERE source_platform = ? AND source_account = ? AND source_id = ? " +
                        "AND target_platform = ? AND target_account = ? AND state = 'CONFIRMED' AND target_id = ? AND source_date = ? AND last_source_date = ? AND note_state = 'CONFIRMED' AND note_id = ? AND note_date = ? AND note_description = ? AND note_previous_source_date IS ?",
                    *key, note.targetId, note.sourceDate.toString(), note.lastSourceDate.toString(), note.oldNote.id, note.oldNote.date.toString(), note.oldNote.description, note.oldNotePreviousSourceDate?.toString(),
                )
            }
            if (claimed != 1) throw PlatformException(request.targetPlatform, "The move note record changed; preview again")
            try {
                requireSameAccounts()
                val noteId = if (note.oldNote == null) {
                    val id = targetRepository.createCopyOnceNote(date, MOVE_NOTE_NAME, description, externalId)
                    if ((id.toLongOrNull() ?: 0) <= 0) throw PlatformException(request.targetPlatform, "The move note ID is invalid")
                    val stored = jdbc.update(
                        "UPDATE copy_once_records SET note_id = ? WHERE source_platform = ? AND source_account = ? AND source_id = ? " +
                            "AND target_platform = ? AND target_account = ? AND note_state = 'PENDING' AND note_id IS NULL",
                        id, *key,
                    )
                    if (stored != 1) throw PlatformException(request.targetPlatform, "The pending move note ID could not be recorded")
                    id
                } else {
                    targetRepository.updateCopyOnceNote(note.oldNote.id, date, description)
                    note.oldNote.id
                }
                val expected = CopyOnceCalendarNote(noteId, date, MOVE_NOTE_NAME, description, externalId)
                if (targetRepository.getCopyOnceNote(noteId) != expected) {
                    throw PlatformException(request.targetPlatform, "Could not verify the move note")
                }
                val confirmed = jdbc.update(
                    "UPDATE copy_once_records SET note_state = 'CONFIRMED', note_date = ?, note_description = ?, last_source_date = ?, note_previous_source_date = ? " +
                        "WHERE source_platform = ? AND source_account = ? AND source_id = ? AND target_platform = ? AND target_account = ? " +
                        "AND note_state = 'PENDING' AND note_id = ?",
                    date.toString(), description, date.toString(), note.notePreviousSourceDate?.toString(), *key, noteId,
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

    private fun prepare(
        request: CopyFromCalendarToCalendarRequest,
        windowSettings: CopyOnceWindowSettings,
    ): Plan {
        if (request.startDate > request.endDate) {
            throw PlatformException(request.targetPlatform, "Start date must not be after end date")
        }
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
        val isTrainingPeaksToIntervals =
            request.sourcePlatform == Platform.TRAINING_PEAKS && request.targetPlatform == Platform.INTERVALS
        if (!isTrainingPeaksToIntervals && source.any {
                it.date == null || it.date !in request.startDate..request.endDate ||
                    (it.details.externalData.idFor(request.sourcePlatform)?.toLongOrNull() ?: 0) <= 0
            }) {
            throw PlatformException(request.sourcePlatform, "A source workout has an invalid ID or date; nothing was changed")
        }
        val defaultTime = request.defaultStartTime?.takeIf { it.isNotBlank() }?.let {
            try {
                LocalTime.parse(it)
            } catch (e: DateTimeParseException) {
                throw PlatformException(request.targetPlatform, "Invalid default start time: $it")
            }
        }
        val targetStart: LocalDate
        val targetEnd: LocalDate
        try {
            targetStart = request.startDate.minusDays(
                if (isTrainingPeaksToIntervals) windowSettings.lookbackDays.toLong() else 14,
            )
            targetEnd = request.endDate.plusDays(
                if (isTrainingPeaksToIntervals) windowSettings.lookaheadDays.toLong() else 14,
            )
        } catch (e: DateTimeException) {
            val searchWindow = if (isTrainingPeaksToIntervals) "the configured duplicate-check window" else "14 days"
            throw PlatformException(request.targetPlatform, "Cannot search $searchWindow around the selected range")
        }
        val targets = if (isTrainingPeaksToIntervals) {
            targetRepository.getCopyOnceDestinationEvents(targetStart, targetEnd)
                .filter { it.date in targetStart..targetEnd }
                .map { event ->
                    Workout(
                        WorkoutDetails(
                            TrainingType.UNKNOWN,
                            event.name,
                            event.description,
                            null,
                            null,
                            ExternalData.empty().withIntervals(event.id),
                        ),
                        event.date,
                        null,
                        intervalsExternalId = event.externalId,
                    )
                }
        } else {
            targetRepository.getWorkoutsForReconciliation(targetStart, targetEnd)
        }
        if (!isTrainingPeaksToIntervals && targets.any { it.date == null || it.date !in targetStart..targetEnd }) {
            throw PlatformException(request.targetPlatform, "A destination workout is outside the search range; nothing was changed")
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
        fun skip(workout: Workout, reason: SkippedSyncReason, candidates: List<Workout> = emptyList(), recordedId: String? = null, outsideDate: LocalDate? = null, relatedDate: LocalDate? = null, destinationCheck: CopyOnceDestinationCheck? = null, possibleDestinations: List<CopyOncePossibleDestination> = emptyList()) {
            skipped.add(SkippedSyncWorkout(
                workout.date ?: request.startDate, workout.details.name, null,
                (candidates.mapNotNull { it.details.externalData.intervalsId } +
                    listOfNotNull(recordedId.takeIf { request.targetPlatform == Platform.INTERVALS })).distinct(), reason,
                (candidates.mapNotNull { it.details.externalData.trainingPeaksId } +
                    listOfNotNull(recordedId.takeIf { request.targetPlatform == Platform.TRAINING_PEAKS })).distinct(),
                request.sourcePlatform, workout.details.externalData.idFor(request.sourcePlatform),
                outsideDate = outsideDate,
                relatedDate = relatedDate,
                destinationCheck = destinationCheck,
                possibleDestinations = possibleDestinations,
            ))
        }
        for (workout in selected) {
            val sourceId = if (isTrainingPeaksToIntervals) {
                workout.details.externalData.trainingPeaksId
            } else {
                requireNotNull(workout.details.externalData.idFor(request.sourcePlatform))
            }
            if (isTrainingPeaksToIntervals &&
                ((sourceId?.toLongOrNull() ?: 0) <= 0 || workout.date == null || workout.date !in request.startDate..request.endDate)) {
                skip(workout, if ((sourceId?.toLongOrNull() ?: 0) <= 0) {
                    SkippedSyncReason.COPY_ONCE_INVALID_SOURCE_ID
                } else {
                    SkippedSyncReason.COPY_ONCE_UNCERTAIN
                })
                continue
            }
            if (sourceId == null || sourceIds[sourceId]?.size != 1 ||
                (!isTrainingPeaksToIntervals && workout.protectedFromTrainerRoadSync)) {
                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN)
                continue
            }
            val markers = if (isTrainingPeaksToIntervals) emptyList() else
                CopyOnceMarker.parseDescription(workout.details.description)
            if (!isTrainingPeaksToIntervals &&
                (markers == null || markers.any { it.source != request.sourcePlatform || it.sourceId != sourceId })) {
                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN)
                continue
            }
            val relevant = markers.orEmpty().filter { it.target == request.targetPlatform && it.targetAccount == targetAccount }
            val recorded = findRecord(request, sourceAccount, sourceId, targetAccount)
            var record = recorded
            fun findCandidates(): List<Workout> {
                val key = SourceEventKey.from(request.sourcePlatform, workout.details.externalData)
                return targets.filter { target ->
                    val keyMatches = key != null && SourceEventKey.parse(target.intervalsExternalId) == key
                    val notesContainId = sourceId in ExternalData.idsInDescription(request.sourcePlatform, target.details.description)
                    val reverseLink = reverseMarkerMatches(request, sourceAccount, sourceId, target)
                    val referencedDestination = workout.details.externalData.idFor(request.targetPlatform)?.let {
                        it == target.details.externalData.idFor(request.targetPlatform)
                    } == true
                    keyMatches || notesContainId || reverseLink || referencedDestination ||
                        target.details.externalData.idFor(request.sourcePlatform) == sourceId
                }
            }
            fun possibleDestinations(recordedId: String?): List<CopyOncePossibleDestination> =
                findCandidates().mapNotNull { candidate ->
                    val id = candidate.details.externalData.idFor(request.targetPlatform)
                    if (id == null || id == recordedId) null
                    else CopyOncePossibleDestination(id, requireNotNull(candidate.date))
                }.distinct()
            val recordForLegacyChecks = record
            if (!isTrainingPeaksToIntervals &&
                (relevant.size > 1 || recordForLegacyChecks?.state == "PENDING" ||
                    (recordForLegacyChecks != null && (recordForLegacyChecks.state != "CONFIRMED" || (recordForLegacyChecks.targetId?.toLongOrNull() ?: 0) <= 0 ||
                        (relevant.isNotEmpty() && relevant.single().targetId != recordForLegacyChecks.targetId))))) {
                val recordedTargets = targets.filter {
                    it.details.externalData.idFor(request.targetPlatform) == recordForLegacyChecks?.targetId &&
                        recordForLegacyChecks?.targetId != null
                }
                var destinationCheck: CopyOnceDestinationCheck? = null
                val recordedDate = if (recordForLegacyChecks?.state == "CONFIRMED" &&
                    (recordForLegacyChecks.targetId?.toLongOrNull() ?: 0) > 0) {
                    when (recordedTargets.size) {
                        1 -> recordedTargets.single().date
                        0 -> try {
                            targetRepository.getWorkoutLocation(requireNotNull(recordForLegacyChecks.targetId)).also {
                                if (it == null) destinationCheck = CopyOnceDestinationCheck.NOT_FOUND_OR_INACCESSIBLE
                            }
                        } catch (e: FeignException) {
                            destinationCheck = CopyOnceDestinationCheck.LOOKUP_FAILED
                            null
                        } catch (e: PlatformException) {
                            destinationCheck = CopyOnceDestinationCheck.LOOKUP_FAILED
                            null
                        }
                        else -> {
                            destinationCheck = CopyOnceDestinationCheck.MULTIPLE_MATCHES
                            null
                        }
                    }
                } else null
                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedTargets, recordForLegacyChecks?.targetId,
                    relatedDate = recordedDate, destinationCheck = destinationCheck,
                    possibleDestinations = possibleDestinations(recordForLegacyChecks?.targetId))
                continue
            }
            val marker = if (isTrainingPeaksToIntervals) {
                val sourceKey = SourceEventKey.from(Platform.TRAINING_PEAKS, workout.details.externalData)
                val matches = targets.filter {
                    sourceKey != null && SourceEventKey.parseTrainingPeaksExternalId(it.intervalsExternalId) == sourceKey &&
                        it.date != null && it.date in targetStart..targetEnd
                }
                val pendingNote = recorded?.noteState != null && recorded.noteState != "CONFIRMED"
                if (pendingNote) {
                    skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN, recordedId = recorded.targetId)
                }
                when {
                    recorded != null &&
                        (recorded.state != "CONFIRMED" || (recorded.targetId?.toLongOrNull() ?: 0) <= 0) -> {
                        skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, matches, recorded.targetId)
                        continue
                    }
                    matches.size > 1 -> {
                        skip(
                            workout,
                            SkippedSyncReason.COPY_ONCE_UNCERTAIN,
                            matches,
                            destinationCheck = CopyOnceDestinationCheck.MULTIPLE_MATCHES,
                            possibleDestinations = matches.mapNotNull { target ->
                                val id = target.details.externalData.intervalsId
                                val date = target.date
                                if (id != null && date != null) CopyOncePossibleDestination(id, date) else null
                            },
                        )
                        continue
                    }
                    matches.isEmpty() -> {
                        if (pendingNote) continue
                        if (recorded != null) {
                            CopyOnceMarker(
                                request.sourcePlatform,
                                sourceId,
                                request.targetPlatform,
                                targetAccount,
                                requireNotNull(recorded.targetId),
                            )
                        } else {
                            val sourceMarkers = CopyOnceMarker.parseDescription(workout.details.description)
                            if (sourceMarkers == null) {
                                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN)
                                continue
                            }
                            val sourceMarker =
                                sourceMarkers.filter {
                                    it.source == request.sourcePlatform &&
                                        it.sourceId == sourceId &&
                                        it.target == request.targetPlatform &&
                                        it.targetAccount == targetAccount
                                }
                            val possible =
                                targets.filter { target ->
                                    sourceId in ExternalData.idsInDescription(Platform.TRAINING_PEAKS, target.details.description) ||
                                        workout.details.externalData.trainerRoadActivityId?.let {
                                            it in ExternalData.trainerRoadActivityIdsInDescription(target.details.description)
                                        } == true
                                }
                            if (possible.isNotEmpty() || sourceMarker.isNotEmpty()) {
                                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, possible, sourceMarker.singleOrNull()?.targetId)
                            } else {
                                copies.add(Action(workout.withStartTime(workout.startTime ?: defaultTime), null))
                            }
                            continue
                        }
                    }
                    else -> {
                        val targetId = requireNotNull(matches.single().details.externalData.intervalsId)
                        if (recorded != null && recorded.targetId != targetId) {
                            skip(
                                workout,
                                SkippedSyncReason.COPY_ONCE_UNCERTAIN,
                                matches,
                                recorded.targetId,
                                possibleDestinations = listOf(CopyOncePossibleDestination(targetId, requireNotNull(matches.single().date))),
                            )
                            continue
                        }
                        record = recorded?.takeIf { it.state == "CONFIRMED" && it.targetId == targetId }
                        CopyOnceMarker(request.sourcePlatform, sourceId, request.targetPlatform, targetAccount, targetId)
                    }
                }
            } else {
                relevant.singleOrNull() ?: record?.targetId?.let {
                    CopyOnceMarker(request.sourcePlatform, sourceId, request.targetPlatform, targetAccount, it)
                }
            }
            if (marker != null) {
                val destination = targets.filter { it.details.externalData.idFor(request.targetPlatform) == marker.targetId }
                handledTargetIds.add(marker.targetId)
                var targetDate: LocalDate? = null
                var locationVerified = false
                var identityConflict = false
                if (destination.size == 1) {
                    val foundDate = requireNotNull(destination.single().date)
                    targetDate = foundDate
                    locationVerified = true
                    if (foundDate in request.startDate..request.endDate || isTrainingPeaksToIntervals) {
                        matched.add(MatchedSyncWorkout(
                            requireNotNull(workout.date), workout.details.name, null, request.sourcePlatform, sourceId,
                            marker.targetId.takeIf { request.targetPlatform == Platform.INTERVALS }, foundDate,
                        ))
                        val existing = destination.single()
                        if (isTrainingPeaksToIntervals &&
                            record == null &&
                            SourceEventKey.parse(existing.intervalsExternalId) ==
                            SourceEventKey.from(request.sourcePlatform, workout.details.externalData) &&
                            hasMatchingSourceMarker(workout, marker) &&
                            hasConsistentSourceDescription(request.sourcePlatform, sourceId, existing.details.description)
                        ) {
                            val claims =
                                requireNotNull(
                                    jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM copy_once_records " +
                                            "WHERE target_platform = ? AND target_account = ? AND target_id = ?",
                                        Int::class.java,
                                        request.targetPlatform.name,
                                        targetAccount,
                                        marker.targetId,
                                    ),
                                )
                            if (claims == 0) {
                                trackedDates.add(TrackDate(workout, marker.targetId, foundDate, null))
                            } else {
                                identityConflict = true
                                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, destination, marker.targetId)
                            }
                        }
                    } else {
                        skip(workout, SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW, recordedId = marker.targetId, outsideDate = foundDate)
                    }
                } else if (destination.isEmpty()) {
                    try {
                        val date = targetRepository.getWorkoutLocation(marker.targetId)
                        targetDate = date
                        locationVerified = date != null && date !in request.startDate..request.endDate
                        when {
                            date == null -> skip(workout, SkippedSyncReason.COPY_ONCE_MISSING, recordedId = marker.targetId,
                                possibleDestinations = possibleDestinations(marker.targetId))
                            date !in request.startDate..request.endDate ->
                                skip(workout, SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW, recordedId = marker.targetId, outsideDate = date)
                            else -> skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = marker.targetId)
                        }
                    } catch (e: FeignException) {
                        skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = marker.targetId, destinationCheck = CopyOnceDestinationCheck.LOOKUP_FAILED)
                    } catch (e: PlatformException) {
                        skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, recordedId = marker.targetId, destinationCheck = CopyOnceDestinationCheck.LOOKUP_FAILED)
                    }
                } else {
                    skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, destination, marker.targetId, destinationCheck = CopyOnceDestinationCheck.MULTIPLE_MATCHES)
                }
                val date = requireNotNull(workout.date)
                val noteCount = notes.size
                if (request.sourcePlatform == Platform.TRAINING_PEAKS && request.targetPlatform == Platform.INTERVALS &&
                    (!isTrainingPeaksToIntervals || recorded == null || record != null)) {
                    var existingNote: CopyOnceCalendarNote? = null
                    val invalidNote = if (request.copyOnceMoveNotes && record?.noteState == "CONFIRMED" &&
                        record.noteId != null && record.noteDate != null && record.noteDescription != null) {
                        try {
                            existingNote = targetRepository.getCopyOnceNote(requireNotNull(record.noteId))
                            val current = existingNote
                            current == null || current.name != MOVE_NOTE_NAME ||
                                current.externalId != noteExternalId(sourceId, marker.targetId) ||
                                current.date != record.noteDate || current.description != record.noteDescription
                        } catch (e: FeignException) {
                            true
                        } catch (e: PlatformException) {
                            true
                        }
                    } else false
                    if (invalidNote) {
                        skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN, recordedId = marker.targetId)
                    }
                    val pendingNote = record?.noteState != null && record.noteState != "CONFIRMED"
                    if (request.copyOnceMoveNotes &&
                        locationVerified &&
                        targetDate != null &&
                        !invalidNote &&
                        !pendingNote &&
                        !identityConflict
                    ) {
                        if (record == null && trackedDates.none { it.source == workout && it.targetId == marker.targetId }) {
                            skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, destination, marker.targetId)
                        } else if (record != null && hasInvalidNoteRecord(record)) {
                            skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN, recordedId = marker.targetId)
                        } else if (record != null && record.lastSourceDate == null) {
                            trackedDates.add(TrackDate(workout, marker.targetId, targetDate, record))
                        } else if (record != null) {
                            val sourceDate = requireNotNull(record.sourceDate)
                            val lastSourceDate = requireNotNull(record.lastSourceDate)
                            val sourceMoved = lastSourceDate != date
                            val needsInitialNote = sourceMoved && targetDate != date
                            if (needsInitialNote || record.noteState == "CONFIRMED") {
                                val previousSourceDate = if (sourceMoved) lastSourceDate else record.notePreviousSourceDate
                                val description = moveNoteDescription(workout, sourceDate, marker.targetId, targetDate, previousSourceDate)
                                if (record.noteState == null) {
                                    notes.add(MoveNote(workout, sourceDate, lastSourceDate, marker.targetId, targetDate, null, description, previousSourceDate, null))
                                } else if (sourceMoved || record.noteDate != date || !noteDescriptionMatches(record.noteDescription, description)) {
                                    val current = requireNotNull(existingNote)
                                    if (current.date !in request.startDate..request.endDate) {
                                        skip(workout, SkippedSyncReason.COPY_ONCE_NOTE_OUTSIDE_WINDOW, recordedId = marker.targetId, outsideDate = current.date)
                                    } else {
                                        notes.add(MoveNote(workout, sourceDate, lastSourceDate, marker.targetId, targetDate, current, description, previousSourceDate, record.notePreviousSourceDate))
                                    }
                                }
                            } else if (sourceMoved) {
                                trackedDates.add(TrackDate(workout, marker.targetId, targetDate, record))
                            }
                        }
                    }
                }
                if (isTrainingPeaksToIntervals && locationVerified && targetDate != null && targetDate != date) {
                    skip(
                        workout,
                        SkippedSyncReason.COPY_ONCE_DATES_DIFFER,
                        recordedId = marker.targetId,
                        relatedDate = targetDate,
                    )
                } else if (notes.size == noteCount && locationVerified && targetDate != null &&
                    targetDate != date && targetDate in request.startDate..request.endDate) {
                    skip(workout,
                        if (record?.lastSourceDate != null && record.lastSourceDate != date) SkippedSyncReason.COPY_ONCE_SOURCE_DATE_CHANGED
                        else SkippedSyncReason.COPY_ONCE_DATES_DIFFER,
                        recordedId = marker.targetId, relatedDate = targetDate)
                }
                continue
            }
            val candidates = findCandidates()
            handledTargetIds.addAll(candidates.mapNotNull { it.details.externalData.idFor(request.targetPlatform) })
            if (candidates.size > 1 || candidates.any {
                    it.protectedFromTrainerRoadSync || (it.details.externalData.idFor(request.targetPlatform)?.toLongOrNull() ?: 0) <= 0 ||
                        workout.details.externalData.hasConflictingTrainerRoadId(it.details.externalData) ||
                        workout.details.externalData.hasConflictingTrainerRoadActivityId(it.details.externalData) ||
                        !(isClearMatch(request, sourceAccount, sourceId, it, targetRepository) ||
                            (requireNotNull(it.date) !in request.startDate..request.endDate &&
                                workout.details.externalData.idFor(request.targetPlatform) == it.details.externalData.idFor(request.targetPlatform) &&
                                hasConsistentSourceMetadata(request.sourcePlatform, sourceId, it)))
                }) {
                skip(workout, SkippedSyncReason.COPY_ONCE_UNCERTAIN, candidates)
            } else if (candidates.size == 1) {
                val candidate = candidates.single()
                val foundDate = requireNotNull(candidate.date)
                if (foundDate !in request.startDate..request.endDate) {
                    skip(workout, SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW,
                        candidates, outsideDate = foundDate)
                } else {
                    adoptions.add(Action(workout, candidate))
                }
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
        for (target in targets.filter { requireNotNull(it.date) in request.startDate..request.endDate }) {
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
            "SELECT state, target_id, source_date, last_source_date, note_state, note_id, note_date, note_description, note_previous_source_date FROM copy_once_records WHERE source_platform = ? AND source_account = ? AND source_id = ? AND target_platform = ? AND target_account = ?",
            { row, _ -> Record(row.getString("state"), row.getString("target_id"),
                row.getString("source_date")?.let(LocalDate::parse), row.getString("last_source_date")?.let(LocalDate::parse),
                row.getString("note_state"), row.getString("note_id"),
                row.getString("note_date")?.let(LocalDate::parse), row.getString("note_description"),
                row.getString("note_previous_source_date")?.let(LocalDate::parse)) },
            request.sourcePlatform.name, sourceAccount, sourceId, request.targetPlatform.name, targetAccount,
        )
        return records.singleOrNull()
    }

    private fun noteExternalId(sourceId: String, targetId: String) = "tp2i-note:v1:tp:$sourceId:$targetId"

    private fun hasInvalidNoteRecord(record: Record): Boolean =
        when {
            record.sourceDate == null && record.lastSourceDate != null -> true
            record.noteState == null ->
                listOf(record.noteId, record.noteDate, record.noteDescription, record.notePreviousSourceDate).any { it != null }
            record.noteState == "CONFIRMED" ->
                record.noteId == null || record.noteDate == null || record.noteDescription == null
            else -> false
        }

    private fun noteDescriptionMatches(recorded: String?, description: String): Boolean {
        if (recorded == description) return true
        val timestamp = recorded?.removePrefix("$description\n$COPY_CHECKED_AT") ?: return false
        if (timestamp == recorded) return false
        return try {
            Instant.parse(timestamp)
            true
        } catch (_: DateTimeParseException) {
            false
        }
    }

    private fun moveNoteDescription(workout: Workout, originalDate: LocalDate, targetId: String, targetDate: LocalDate, previousSourceDate: LocalDate?): String =
        "TrainingPeaks workout: ${workout.details.name}\n" +
            "Recorded source date: $originalDate\n" +
            (previousSourceDate?.let { "Previously confirmed source date: $it\n" } ?: "") +
            "Current source date: ${workout.date}\n" +
            "Existing Intervals.icu copy date: $targetDate\n" +
            (if (workout.date == targetDate) "Status: the source and copy are on the same date again.\n" else "") +
            "Copy once leaves the existing copy unchanged.\n" +
            "TrainingPeaks workout ID: ${workout.details.externalData.trainingPeaksId}\n" +
            "Intervals.icu event ID: $targetId"

    private companion object {
        const val MOVE_NOTE_NAME = "Copy once: source date changed"
        const val COPY_CHECKED_AT = "Copy checked at (UTC): "
    }

    private fun isClearMatch(
        request: CopyFromCalendarToCalendarRequest,
        sourceAccount: String,
        sourceId: String,
        target: Workout,
        repository: WorkoutRepository,
    ): Boolean {
        if (!hasConsistentSourceMetadata(request.sourcePlatform, sourceId, target)) return false
        val storedId = target.details.externalData.idFor(request.sourcePlatform)
        return (storedId == sourceId && repository.hasExplicitSyncId(target, request.sourcePlatform)) ||
            reverseMarkerMatches(request, sourceAccount, sourceId, target)
    }

    private fun hasConsistentSourceMetadata(sourcePlatform: Platform, sourceId: String, target: Workout): Boolean {
        val describedIds = ExternalData.idsInDescription(sourcePlatform, target.details.description)
        val storedId = target.details.externalData.idFor(sourcePlatform)
        return !(CopyOnceMarker.parseDescription(target.details.description) == null ||
            ExternalData.hasAmbiguousMetadata(target.details.description) ||
            (storedId != null && storedId != sourceId) || describedIds.any { it != sourceId })
    }

    private fun hasConsistentSourceDescription(
        sourcePlatform: Platform,
        sourceId: String,
        description: String?,
    ): Boolean =
        CopyOnceMarker.parseDescription(description) != null &&
            !ExternalData.hasAmbiguousMetadata(description) &&
            ExternalData.idsInDescription(sourcePlatform, description).all { it == sourceId }

    private fun hasMatchingSourceMarker(
        source: Workout,
        marker: CopyOnceMarker,
    ): Boolean {
        val markers = CopyOnceMarker.parseDescription(source.details.description) ?: return false
        if (markers.any { it.source != marker.source || it.sourceId != marker.sourceId }) return false
        return markers.filter { it.target == marker.target && it.targetAccount == marker.targetAccount } == listOf(marker)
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
