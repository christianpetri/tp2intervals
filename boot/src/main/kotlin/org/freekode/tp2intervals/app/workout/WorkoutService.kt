package org.freekode.tp2intervals.app.workout

import org.freekode.tp2intervals.app.confguration.ConfigurationService
import org.freekode.tp2intervals.app.confguration.CopyOnceWindowSettings
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.SchedulerTimeZone
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainerRepository
import org.freekode.tp2intervals.domain.workout.SourceEventKey
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.TrainerRoadOccurrenceConflictException
import org.freekode.tp2intervals.rest.workout.DeleteWorkoutRequestDTO
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@Service
class WorkoutService(
    workoutRepositories: List<WorkoutRepository>,
    planRepositories: List<LibraryContainerRepository>,
    private val copyOnceService: CopyOnceService? = null,
    private val configurationService: ConfigurationService? = null,
    private val schedulerTimeZone: SchedulerTimeZone? = null,
) {
    private val log = LoggerFactory.getLogger(this.javaClass)
    private val workoutRepositoryMap = workoutRepositories.associateBy { it.platform() }
    private val planRepositoryMap = planRepositories.associateBy { it.platform() }
    private val calendarLock = Any()

    fun validateCalendarRequest(request: CopyFromCalendarToCalendarRequest) {
        if (request.selectedAddActions != null &&
            (request.trainerRoadSyncMode != TrainerRoadSyncMode.ADD_MISSING || request.expectedActions == null)
        ) {
            throw PlatformException(request.targetPlatform, "Selecting additions requires an Add Missing preview")
        }
        if (request.refreshSynced) {
            throw PlatformException(
                request.targetPlatform,
                "The old refresh option is no longer supported; select the new removal option explicitly",
            )
        }
        if ((request.removeStaleTrainerRoad || request.trainerRoadSyncMode != null) &&
            !(
                request.sourcePlatform in listOf(Platform.TRAINER_ROAD, Platform.TRAINER_ROAD_CALENDAR) &&
                    request.targetPlatform in listOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)
            ) &&
            !isIntervalsTrainingPeaksPair(request.sourcePlatform, request.targetPlatform)
        ) {
            throw PlatformException(
                request.targetPlatform,
                "Calendar reconciliation is supported only between TrainerRoad and its destinations or between Intervals.icu and TrainingPeaks",
            )
        }
        if (request.removeStaleTrainerRoad) {
            throw PlatformException(
                request.targetPlatform,
                "The old removal option is no longer supported; select Mirror and allow removal explicitly",
            )
        }
        if (request.trainerRoadSyncMode == TrainerRoadSyncMode.MIRROR && !request.allowStaleRemoval) {
            throw PlatformException(request.targetPlatform, "Mirror mode requires explicit permission to remove stale workouts")
        }
        if (request.sourcePlatform == Platform.TRAINER_ROAD_CALENDAR &&
            (
                request.trainerRoadSyncMode != TrainerRoadSyncMode.MIRROR ||
                    request.startDate != LocalDate.now(calendarFeedZone(request)) ||
                    request.endDate != request.startDate
            )
        ) {
            throw PlatformException(
                request.sourcePlatform,
                "Calendar feed sync requires Mirror mode and today's date in the scheduler timezone.",
            )
        }
        if (request.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE &&
            !isIntervalsTrainingPeaksPair(request.sourcePlatform, request.targetPlatform)
        ) {
            throw PlatformException(request.sourcePlatform, "Copy once is supported only between TrainingPeaks and Intervals.icu")
        }
        if (request.copyOnceMoveNotes &&
            (
                request.trainerRoadSyncMode != TrainerRoadSyncMode.COPY_ONCE ||
                    request.sourcePlatform != Platform.TRAINING_PEAKS ||
                    request.targetPlatform != Platform.INTERVALS
            )
        ) {
            throw PlatformException(request.targetPlatform, "Move notes require Copy once from TrainingPeaks to Intervals.icu")
        }
        if (request.startDate > request.endDate) {
            throw PlatformException(request.sourcePlatform, "Start date must not be after end date")
        }
    }

    private fun isIntervalsTrainingPeaksPair(
        source: Platform,
        target: Platform,
    ) = setOf(source, target) == setOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)

    private fun calendarFeedZone(request: CopyFromCalendarToCalendarRequest) =
        schedulerTimeZone?.resolve(
            C2CTodayScheduledRequest(
                request.types,
                request.skipSynced,
                request.sourcePlatform,
                request.targetPlatform,
            ),
        ) ?: ZoneId.systemDefault()

    fun calendarFeedToday(target: Platform): LocalDate {
        if (target !in listOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)) {
            throw PlatformException(target, "Unsupported calendar feed destination.")
        }
        val request =
            C2CTodayScheduledRequest(
                emptyList(),
                true,
                Platform.TRAINER_ROAD_CALENDAR,
                target,
            )
        val zone = schedulerTimeZone?.resolve(request) ?: ZoneId.systemDefault()
        return LocalDate.now(zone)
    }

    fun calendarFeedAccounts(target: Platform): Pair<String, String> {
        if (target !in listOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)) {
            throw PlatformException(target, "Unsupported calendar feed destination.")
        }
        return requireNotNull(workoutRepositoryMap[Platform.TRAINER_ROAD_CALENDAR]).calendarAccountId() to
            requireNotNull(workoutRepositoryMap[target]).calendarAccountId()
    }

    fun copyWorkoutsC2C(request: CopyFromCalendarToCalendarRequest): CopyWorkoutsResponse =
        synchronized(calendarLock) { executeCalendarCopy(request) }

    private fun executeCalendarCopy(
        request: CopyFromCalendarToCalendarRequest,
        requireIdentified: Boolean = false,
    ): CopyWorkoutsResponse {
        log.info(
            "Received calendar sync: source={}, target={}, mode={}",
            request.sourcePlatform,
            request.targetPlatform,
            request.trainerRoadSyncMode,
        )
        validateCalendarRequest(request)
        if (request.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE) {
            return requireNotNull(copyOnceService).execute(request, copyOnceWindowSettings()).also { logSyncResult(request, it) }
        }
        if (request.trainerRoadSyncMode == null &&
            request.skipSynced &&
            request.targetPlatform == Platform.INTERVALS &&
            request.sourcePlatform in listOf(Platform.TRAINER_ROAD, Platform.TRAINING_PEAKS)
        ) {
            return executeCalendarCopy(request.copy(trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING), requireIdentified = true)
        }
        if (request.trainerRoadSyncMode != null) {
            var plan = prepareCalendarSync(request)
            if (requireIdentified && plan.unidentifiedActivityDates.isNotEmpty()) {
                throw PlatformException(
                    request.sourcePlatform,
                    "TrainerRoad activities have no workout IDs; review them before copying this date range",
                )
            }
            if (request.expectedActions != null && request.expectedActions != plan.actions()) {
                throw SyncPreviewConflictException(request.targetPlatform, "The sync plan changed; preview again before syncing")
            }
            request.selectedAddActions?.let { selected ->
                val actions = plan.actions()
                if (selected.isEmpty() ||
                    selected.distinct().size != selected.size ||
                    actions.distinct().size != actions.size ||
                    selected.any { it.action != SyncAction.ADD || it !in actions }
                ) {
                    throw PlatformException(request.targetPlatform, "Invalid selected additions; preview again")
                }
                val selectedSet = selected.toSet()
                plan =
                    plan.copy(
                        toCopy =
                            plan.toCopy.filter { workout ->
                                plan
                                    .copy(toCopy = listOf(workout), toUpdate = emptyList(), toRemove = emptyList())
                                    .actions()
                                    .single() in selectedSet
                            },
                    )
            }
            if (request.trainerRoadSyncMode == TrainerRoadSyncMode.MIRROR &&
                request.expectedActions != null &&
                request.sourcePlatform in listOf(Platform.TRAINER_ROAD, Platform.TRAINER_ROAD_CALENDAR) &&
                request.expectedUnidentifiedActivityDates?.distinct()?.sorted() != plan.unidentifiedActivityDates
            ) {
                throw SyncPreviewConflictException(
                    request.targetPlatform,
                    "The unidentified TrainerRoad activities changed after preview; preview again before syncing",
                )
            }
            val target = workoutRepositoryMap[request.targetPlatform]!!
            val lateConflicts = mutableListOf<Pair<Pair<Workout, Workout>, TrainerRoadOccurrenceConflictException>>()
            if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                target.saveTrainerRoadWorkoutsToCalendar(plan.toCopy)
                plan.toUpdate.forEach { update ->
                    try {
                        target.updateSyncedWorkout(update.first, update.second)
                    } catch (e: TrainerRoadOccurrenceConflictException) {
                        lateConflicts.add(update to e)
                    }
                }
                plan.toRemove.forEach { target.deleteSyncedWorkout(it) }
            } else {
                target.saveSyncedWorkouts(request.sourcePlatform, plan.toCopy)
                plan.toUpdate.forEach { (source, existing) -> target.updateSyncedWorkout(source, existing, request.sourcePlatform) }
                plan.toRemove.forEach { target.deleteSyncedWorkout(it, request.sourcePlatform) }
            }
            val actualPlan =
                if (lateConflicts.isEmpty()) {
                    plan
                } else {
                    plan.copy(
                        toUpdate = plan.toUpdate.filterNot { update -> lateConflicts.any { it.first === update } },
                        skippedWorkouts =
                            plan.skippedWorkouts +
                                lateConflicts.map { (update, error) ->
                                    skippedWorkout(
                                        request.sourcePlatform,
                                        update.first,
                                        SkippedSyncReason.CONFLICTING_TRAINERROAD_OCCURRENCE_ID,
                                        listOf(update.second),
                                        listOf(error.targetActivityId),
                                    )
                                },
                    )
                }
            return actualPlan.response(request).also { logSyncResult(request, it) }
        }
        val sourceWorkoutRepository = workoutRepositoryMap[request.sourcePlatform]!!
        val targetWorkoutRepository = workoutRepositoryMap[request.targetPlatform]!!

        val allWorkoutsToSync = sourceWorkoutRepository.getWorkoutsFromCalendar(request.startDate, request.endDate)
        val workoutsMatchingTypes = allWorkoutsToSync.filter { request.types.contains(it.details.type) }
        val filteredOutCount = allWorkoutsToSync.size - workoutsMatchingTypes.size
        var filteredWorkoutsToSync = workoutsMatchingTypes
        val defaultStartTime =
            request.defaultStartTime?.takeIf { it.isNotBlank() }?.let {
                try {
                    LocalTime.parse(it)
                } catch (e: Exception) {
                    throw PlatformException(request.targetPlatform, "Invalid default start time: $it")
                }
            }
        filteredWorkoutsToSync =
            filteredWorkoutsToSync.map {
                it.withStartTime(
                    if (request.sourcePlatform ==
                        Platform.TRAINER_ROAD
                    ) {
                        it.startTime ?: defaultStartTime
                    } else {
                        defaultStartTime
                    },
                )
            }
        var alreadySyncedCount = 0
        if (request.skipSynced) {
            val plannedWorkouts =
                if (request.sourcePlatform == Platform.TRAINER_ROAD && request.targetPlatform == Platform.INTERVALS) {
                    targetWorkoutRepository.getWorkoutsForReconciliation(request.startDate, request.endDate)
                } else {
                    targetWorkoutRepository.getWorkoutsFromCalendar(request.startDate, request.endDate)
                }
            val notSyncedWorkouts =
                filteredWorkoutsToSync.filter { source ->
                    plannedWorkouts.none { target -> target.isSameForSync(source) }
                }
            alreadySyncedCount = filteredWorkoutsToSync.size - notSyncedWorkouts.size
            filteredWorkoutsToSync = notSyncedWorkouts
        }

        if (request.sourcePlatform == Platform.TRAINER_ROAD && request.targetPlatform == Platform.INTERVALS) {
            targetWorkoutRepository.saveTrainerRoadWorkoutsToCalendar(filteredWorkoutsToSync)
        } else if (request.targetPlatform == Platform.INTERVALS && request.sourcePlatform == Platform.TRAINING_PEAKS) {
            targetWorkoutRepository.saveSyncedWorkouts(request.sourcePlatform, filteredWorkoutsToSync)
        } else {
            targetWorkoutRepository.saveWorkoutsToCalendar(filteredWorkoutsToSync)
        }
        val response =
            CopyWorkoutsResponse(
                filteredWorkoutsToSync.size,
                filteredOutCount,
                request.startDate,
                request.endDate,
                ExternalData.empty(), // TODO figure smth better
                alreadySyncedCount,
            )
        logSyncResult(request, response)
        return response
    }

    private fun logSyncResult(
        request: CopyFromCalendarToCalendarRequest,
        response: CopyWorkoutsResponse,
    ) {
        log.info(
            "Calendar sync completed: source={}, target={}, mode={}, copied={}, updated={}, removed={}, matched={}, skipped={}, filtered={}",
            request.sourcePlatform,
            request.targetPlatform,
            request.trainerRoadSyncMode,
            response.copied,
            response.updated,
            response.removed,
            response.alreadySynced,
            response.skipped,
            response.filteredOut,
        )
    }

    fun previewTrainerRoadSync(request: CopyFromCalendarToCalendarRequest): CopyWorkoutsResponse {
        validateCalendarRequest(request)
        if (request.trainerRoadSyncMode == null) {
            throw PlatformException(request.targetPlatform, "A sync mode is required for preview")
        }

        if (request.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE) {
            return requireNotNull(copyOnceService).preview(request, copyOnceWindowSettings())
        }
        return prepareCalendarSync(request).response(request).also {
            log.debug(
                "Calendar sync preview: source={}, target={}, mode={}, copied={}, updated={}, removed={}, matched={}, skipped={}, filtered={}",
                request.sourcePlatform,
                request.targetPlatform,
                request.trainerRoadSyncMode,
                it.copied,
                it.updated,
                it.removed,
                it.alreadySynced,
                it.skipped,
                it.filteredOut,
            )
        }
    }

    fun previewScheduledCopyOnce(request: C2CTodayScheduledRequest): CopyOnceService.ScheduledPreview {
        val service = requireNotNull(copyOnceService)
        val day = service.scheduledDay(schedulerTimeZone?.resolve(request, requireIntervals = true))
        val calendarRequest = request.forToday(day.date)
        validateCalendarRequest(calendarRequest)
        return service.previewScheduled(calendarRequest, day.timezone, copyOnceWindowSettings())
    }

    fun runScheduled(action: () -> CopyWorkoutsResponse?): CopyWorkoutsResponse? = synchronized(calendarLock) { action() }

    fun executeScheduledCopyOnce(request: C2CTodayScheduledRequest): CopyWorkoutsResponse =
        synchronized(calendarLock) {
            val service = requireNotNull(copyOnceService)
            val day = service.scheduledDay(schedulerTimeZone?.resolve(request, requireIntervals = true))
            val calendarRequest = request.forToday(day.date)
            validateCalendarRequest(calendarRequest)
            val settings = copyOnceWindowSettings()
            val preview = service.previewScheduled(calendarRequest, day.timezone, settings)
            service
                .executeScheduled(
                    calendarRequest,
                    preview,
                    requireNotNull(request.copyOnceSourceAccount),
                    requireNotNull(request.copyOnceTargetAccount),
                    settings,
                ).also { logSyncResult(calendarRequest, it) }
        }

    private fun copyOnceWindowSettings(): CopyOnceWindowSettings =
        configurationService?.copyOnceWindowSettings() ?: CopyOnceWindowSettings()

    fun pendingScheduledCopyOnce(request: C2CTodayScheduledRequest): Int =
        requireNotNull(copyOnceService).countPending(
            request.sourcePlatform,
            requireNotNull(request.copyOnceSourceAccount),
            request.targetPlatform,
            requireNotNull(request.copyOnceTargetAccount),
        )

    private data class CalendarSyncPlan(
        val sourcePlatform: Platform,
        val toCopy: List<Workout>,
        val toUpdate: List<Pair<Workout, Workout>>,
        val toRemove: List<Workout>,
        val matchedWorkouts: List<MatchedSyncWorkout>,
        val filteredOut: Int,
        val skippedWorkouts: List<SkippedSyncWorkout>,
        val unidentifiedActivityDates: List<LocalDate>,
    ) {
        fun actions(): List<SyncPlanAction> {
            fun action(
                kind: SyncAction,
                workout: Workout,
                target: Workout?,
                sourceId: String,
            ) = SyncPlanAction(
                kind,
                requireNotNull(workout.date),
                workout.details.name,
                sourceId.takeIf { sourcePlatform == Platform.TRAINER_ROAD },
                target?.details?.externalData?.intervalsId,
                target?.details?.externalData?.trainingPeaksId,
                sourcePlatform.takeIf { it != Platform.TRAINER_ROAD },
                sourceId.takeIf { sourcePlatform != Platform.TRAINER_ROAD },
                target?.date?.takeIf { it != workout.date },
                workout.details.externalData.trainerRoadActivityId
                    .takeIf { sourcePlatform == Platform.TRAINER_ROAD },
            )
            val sourceIds =
                (toCopy + toUpdate.map { it.first }).associateWith {
                    requireNotNull(it.details.externalData.idFor(sourcePlatform))
                }
            val removedIds =
                toRemove.associateWith {
                    requireNotNull(it.details.externalData.idFor(sourcePlatform))
                }
            return (
                toCopy.map { action(SyncAction.ADD, it, null, sourceIds.getValue(it)) } +
                    toUpdate.map { (source, target) -> action(SyncAction.UPDATE, source, target, sourceIds.getValue(source)) } +
                    toRemove.map { action(SyncAction.REMOVE, it, it, removedIds.getValue(it)) }
            ).sortedWith(
                compareBy(
                    { it.date },
                    { it.action },
                    { it.sourcePlatform },
                    { it.sourceId },
                    { it.trainerRoadId },
                    { it.sourceEventId },
                    { it.intervalsId },
                    { it.trainingPeaksId },
                    { it.previousDate },
                    { it.name },
                ),
            )
        }

        fun response(request: CopyFromCalendarToCalendarRequest) =
            CopyWorkoutsResponse(
                toCopy.size,
                filteredOut,
                request.startDate,
                request.endDate,
                ExternalData.empty(),
                matchedWorkouts.size,
                toRemove.size,
                skippedWorkouts.size,
                toUpdate.size,
                actions(),
                unidentifiedActivityDates,
                skippedWorkouts,
                matchedWorkouts,
            )
    }

    private fun skippedWorkout(
        sourcePlatform: Platform,
        workout: Workout,
        reason: SkippedSyncReason,
        targets: List<Workout>,
        targetEventIds: List<String> = targets.mapNotNull { it.details.externalData.trainerRoadActivityId },
    ) = SkippedSyncWorkout(
        requireNotNull(workout.date),
        workout.details.name,
        workout.details.externalData.idFor(sourcePlatform),
        targets.mapNotNull { it.details.externalData.intervalsId },
        reason,
        (
            targets.mapNotNull { it.details.externalData.trainingPeaksId } +
                listOfNotNull(
                    workout.details.externalData.trainingPeaksId
                        .takeIf { reason == SkippedSyncReason.REFERENCED_TRAININGPEAKS_WORKOUT },
                )
        ).distinct(),
        sourcePlatform.takeIf { it != Platform.TRAINER_ROAD },
        workout.details.externalData
            .idFor(sourcePlatform)
            .takeIf { sourcePlatform != Platform.TRAINER_ROAD },
        workout.details.externalData.trainerRoadActivityId
            .takeIf { sourcePlatform == Platform.TRAINER_ROAD },
        targetEventIds.distinct(),
    )

    private fun prepareCalendarSync(request: CopyFromCalendarToCalendarRequest): CalendarSyncPlan {
        val mode = requireNotNull(request.trainerRoadSyncMode)
        val sourceRepository = workoutRepositoryMap[request.sourcePlatform]!!
        val sourceResult =
            if (request.sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
                sourceRepository.getCalendarFeedReconciliationSource(request.startDate, request.endDate, calendarFeedZone(request))
            } else if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                sourceRepository.getTrainerRoadReconciliationSource(request.startDate, request.endDate)
            } else if (request.sourcePlatform == Platform.INTERVALS) {
                TrainerRoadReconciliationSource(
                    sourceRepository.getWorkoutsForReconciliationSource(request.startDate, request.endDate, request.types),
                    emptyList(),
                )
            } else {
                TrainerRoadReconciliationSource(
                    sourceRepository.getWorkoutsForReconciliation(request.startDate, request.endDate),
                    emptyList(),
                )
            }
        val source = sourceResult.workouts
        val unidentifiedDates = sourceResult.unidentifiedActivityDates.filter { it in request.startDate..request.endDate }
        if (unidentifiedDates.isNotEmpty()) {
            log.warn("Skipping {} TrainerRoad activities without workout IDs", unidentifiedDates.size)
        }
        if (source.any {
                it.date == null ||
                    it.date !in request.startDate..request.endDate ||
                    it.details.externalData
                        .idFor(request.sourcePlatform)
                        .isNullOrBlank() ||
                    (
                        request.sourcePlatform == Platform.TRAINER_ROAD &&
                            (
                                it.details.externalData.trainerRoadId
                                    ?.toLongOrNull() ?: 0
                            ) <= 0
                    )
            }
        ) {
            throw PlatformException(
                request.sourcePlatform,
                "The source calendar returned a workout without a valid ID and date; no workouts were changed",
            )
        }
        val startTime =
            request.defaultStartTime?.takeIf { it.isNotBlank() }?.let {
                try {
                    LocalTime.parse(it)
                } catch (e: java.time.format.DateTimeParseException) {
                    throw PlatformException(request.targetPlatform, "Invalid default start time: $it")
                }
            }
        val targetRepository = workoutRepositoryMap[request.targetPlatform]!!

        fun eligible(workout: Workout) =
            !workout.protectedFromTrainerRoadSync &&
                if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                    targetRepository.hasExplicitTrainerRoadId(workout)
                } else {
                    targetRepository.hasExplicitSyncId(workout, request.sourcePlatform)
                }
        val targets = targetRepository.getWorkoutsForReconciliation(request.startDate, request.endDate)
        val useEventKeys =
            request.targetPlatform == Platform.INTERVALS &&
                request.sourcePlatform in listOf(Platform.TRAINER_ROAD, Platform.TRAINER_ROAD_CALENDAR, Platform.TRAINING_PEAKS)
        val otherTargets =
            if (useEventKeys) {
                targetRepository.getOtherWorkoutsForReconciliation(
                    request.startDate,
                    request.endDate,
                )
            } else {
                emptyList()
            }
        val allTargets = targets + otherTargets

        fun targetEventKey(target: Workout): SourceEventKey? {
            val external =
                if (request.sourcePlatform == Platform.TRAINING_PEAKS) {
                    SourceEventKey.parseTrainingPeaksExternalId(target.intervalsExternalId)
                } else {
                    SourceEventKey.parse(target.intervalsExternalId)
                }
            if (external?.platform == request.sourcePlatform) return external
            val data = target.details.externalData
            val clear =
                if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                    data.hasClearTrainerRoadActivityId(target.details.description)
                } else {
                    data.hasClearId(request.sourcePlatform, target.details.description)
                }
            return if (clear) SourceEventKey.from(request.sourcePlatform, data) else null
        }

        fun hasConflictingRawTrainingPeaksId(target: Workout): Boolean {
            if (!useEventKeys ||
                request.sourcePlatform != Platform.TRAINING_PEAKS ||
                SourceEventKey.parse(target.intervalsExternalId) != null
            ) {
                return false
            }
            val raw = SourceEventKey.parseTrainingPeaksExternalId(target.intervalsExternalId) ?: return false
            return ExternalData.idsInDescription(Platform.TRAINING_PEAKS, target.details.description).any { it != raw.id }
        }
        val stableSources =
            if (useEventKeys) {
                source
                    .mapNotNull {
                        SourceEventKey.from(request.sourcePlatform, it.details.externalData)?.let { key -> key to it }
                    }.groupBy({ it.first }, { it.second })
            } else {
                emptyMap()
            }
        val stableTargets =
            if (useEventKeys) {
                allTargets
                    .mapNotNull {
                        targetEventKey(it)?.let { key -> key to it }
                    }.groupBy({ it.first }, { it.second })
            } else {
                emptyMap()
            }
        val ambiguousStableTargets =
            if (useEventKeys) {
                allTargets
                    .filter {
                        it.protectedFromTrainerRoadSync ||
                            hasConflictingRawTrainingPeaksId(it)
                    }.flatMap { target ->
                        val ids =
                            if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                                ExternalData.trainerRoadActivityIdsInDescription(target.details.description)
                            } else {
                                ExternalData.idsInDescription(request.sourcePlatform, target.details.description)
                            }
                        ids.mapNotNull { id ->
                            val data =
                                when (request.sourcePlatform) {
                                    Platform.TRAINER_ROAD -> ExternalData.empty().withTrainerRoadActivity(id)
                                    Platform.TRAINER_ROAD_CALENDAR -> ExternalData.empty().withTrainerRoadCalendar(id)
                                    else -> ExternalData.empty().withTrainingPeaks(id)
                                }
                            SourceEventKey.from(request.sourcePlatform, data)?.let { it to target }
                        }
                    }.groupBy({ it.first }, { it.second })
            } else {
                emptyMap()
            }
        val sourceGroups = source.groupBy { it.date to it.details.externalData.idFor(request.sourcePlatform) }
        val referencedTrainingPeaksSources =
            if (request.sourcePlatform == Platform.INTERVALS && request.targetPlatform == Platform.TRAINING_PEAKS) {
                source
                    .filter {
                        !it.details.externalData.trainingPeaksId
                            .isNullOrBlank()
                    }.groupBy { requireNotNull(it.details.externalData.trainingPeaksId) }
            } else {
                emptyMap()
            }
        val targetGroups =
            targets
                .filter {
                    it.date != null &&
                        it.date in request.startDate..request.endDate &&
                        !it.details.externalData
                            .idFor(request.sourcePlatform)
                            .isNullOrBlank()
                }.groupBy { it.date to it.details.externalData.idFor(request.sourcePlatform) }
        val ambiguousTargetGroups =
            targets
                .filter { it.date != null && it.date in request.startDate..request.endDate && !eligible(it) }
                .flatMap { target ->
                    ExternalData
                        .idsInDescription(request.sourcePlatform, target.details.description)
                        .map { id -> (target.date to id) to target }
                }.groupBy({ it.first }, { it.second })
        val toCopy = mutableListOf<Workout>()
        val toUpdate = mutableListOf<Pair<Workout, Workout>>()
        val matched = mutableListOf<MatchedSyncWorkout>()
        val skipped = mutableListOf<SkippedSyncWorkout>()

        fun skip(
            workout: Workout,
            reason: SkippedSyncReason,
            matchingTargets: List<Workout>,
        ) {
            skipped.add(skippedWorkout(request.sourcePlatform, workout, reason, matchingTargets))
        }

        fun recordMatch(workout: Workout) {
            matched.add(
                MatchedSyncWorkout(
                    requireNotNull(workout.date),
                    workout.details.name,
                    workout.details.externalData.trainerRoadId
                        .takeIf { request.sourcePlatform == Platform.TRAINER_ROAD },
                    request.sourcePlatform.takeIf { it != Platform.TRAINER_ROAD },
                    workout.details.externalData
                        .idFor(request.sourcePlatform)
                        .takeIf { request.sourcePlatform != Platform.TRAINER_ROAD },
                ),
            )
        }
        val selected = source.filter { it.details.type in request.types }
        for (sourceWorkout in selected) {
            val workout = sourceWorkout.withStartTime(sourceWorkout.startTime ?: startTime)
            val sourceId = requireNotNull(workout.details.externalData.idFor(request.sourcePlatform))
            val key = workout.date to sourceId
            val referencedTrainingPeaksId =
                workout.details.externalData.trainingPeaksId
                    ?.takeIf { it in referencedTrainingPeaksSources }
            val eventKey = if (useEventKeys) SourceEventKey.from(request.sourcePlatform, workout.details.externalData) else null
            val legacyMatches =
                targetGroups[key].orEmpty().filter {
                    eventKey == null || targetEventKey(it) == null
                }
            val matches =
                if (useEventKeys) {
                    (stableTargets[eventKey].orEmpty() + legacyMatches)
                        .distinctBy { it.details.externalData.intervalsId }
                } else {
                    legacyMatches
                }
            val ambiguousMatches = ambiguousTargetGroups[key].orEmpty()
            val ambiguousStableMatches = ambiguousStableTargets[eventKey].orEmpty()
            val possibleLegacyMoves =
                if (eventKey != null && matches.isEmpty()) {
                    allTargets.filter {
                        it.date != workout.date &&
                            targetEventKey(it) == null &&
                            (
                                it.details.externalData.idFor(request.sourcePlatform) == sourceId ||
                                    sourceId in ExternalData.idsInDescription(request.sourcePlatform, it.details.description)
                            )
                    }
                } else {
                    emptyList()
                }
            val possibleReplacedSources =
                if (request.sourcePlatform == Platform.TRAINING_PEAKS &&
                    request.targetPlatform == Platform.INTERVALS &&
                    matches.isEmpty()
                ) {
                    val occurrenceId = workout.details.externalData.trainerRoadActivityId
                    if (occurrenceId == null) {
                        emptyList()
                    } else {
                        allTargets.filter {
                            occurrenceId in ExternalData.trainerRoadActivityIdsInDescription(it.details.description)
                        }
                    }
                } else {
                    emptyList()
                }
            when {
                workout.protectedFromTrainerRoadSync -> skip(workout, SkippedSyncReason.PROTECTED_EVENT, matches)
                (eventKey != null && stableSources[eventKey].orEmpty().size != 1) ||
                    (legacyMatches.isNotEmpty() && sourceGroups.getValue(key).size != 1) ||
                    (eventKey == null && sourceGroups.getValue(key).size != 1) ->
                    skip(
                        workout,
                        if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                            SkippedSyncReason.DUPLICATE_TRAINERROAD_ID
                        } else {
                            SkippedSyncReason.DUPLICATE_SOURCE_ID
                        },
                        matches,
                    )
                ambiguousMatches.isNotEmpty() ->
                    skip(
                        workout,
                        SkippedSyncReason.PROTECTED_EVENT,
                        (matches + ambiguousMatches).distinctBy { it.details.externalData },
                    )
                ambiguousStableMatches.isNotEmpty() ->
                    skip(
                        workout,
                        SkippedSyncReason.PROTECTED_EVENT,
                        (matches + ambiguousStableMatches).distinctBy { it.details.externalData },
                    )
                possibleLegacyMoves.isNotEmpty() -> skip(workout, SkippedSyncReason.PROTECTED_EVENT, possibleLegacyMoves)
                possibleReplacedSources.isNotEmpty() -> skip(workout, SkippedSyncReason.PROTECTED_EVENT, possibleReplacedSources)
                matches.size > 1 -> skip(workout, SkippedSyncReason.DUPLICATE_INTERVALS_ID, matches)
                referencedTrainingPeaksId != null &&
                    (matches.isEmpty() || matches.any { it.details.externalData.trainingPeaksId != referencedTrainingPeaksId }) -> {
                    val referencedTargets = targets.filter { it.details.externalData.trainingPeaksId == referencedTrainingPeaksId }
                    skip(
                        workout,
                        SkippedSyncReason.REFERENCED_TRAININGPEAKS_WORKOUT,
                        (matches + referencedTargets).distinctBy { it.details.externalData.trainingPeaksId },
                    )
                }
                matches.isEmpty() -> toCopy.add(workout)
                matches
                    .single()
                    .details.externalData.trainingPeaksId
                    ?.let { referencedTrainingPeaksSources[it] }
                    .orEmpty()
                    .any { it.details.externalData.intervalsId != sourceId } ->
                    skip(workout, SkippedSyncReason.PROTECTED_EVENT, matches)
                request.sourcePlatform == Platform.TRAINER_ROAD_CALENDAR && matches.single().date != workout.date ->
                    skip(workout, SkippedSyncReason.PROTECTED_EVENT, matches)
                matches.single().protectedFromTrainerRoadSync || hasConflictingRawTrainingPeaksId(matches.single()) ->
                    skip(workout, SkippedSyncReason.PROTECTED_EVENT, matches)
                request.sourcePlatform == Platform.TRAINER_ROAD &&
                    request.targetPlatform == Platform.TRAINING_PEAKS &&
                    workout.details.externalData.hasConflictingTrainerRoadActivityId(matches.single().details.externalData) ->
                    skip(workout, SkippedSyncReason.CONFLICTING_TRAINERROAD_OCCURRENCE_ID, matches)
                mode == TrainerRoadSyncMode.ADD_MISSING -> recordMatch(workout)
                !eligible(matches.single()) -> {
                    val target = matches.single()
                    val unverifiedRawId =
                        useEventKeys &&
                            request.sourcePlatform == Platform.TRAINING_PEAKS &&
                            SourceEventKey.parse(target.intervalsExternalId) == null &&
                            SourceEventKey.parseTrainingPeaksExternalId(target.intervalsExternalId) != null
                    skip(
                        workout,
                        if (unverifiedRawId) {
                            SkippedSyncReason.UNVERIFIED_TRAININGPEAKS_EXTERNAL_ID
                        } else {
                            SkippedSyncReason.PROTECTED_EVENT
                        },
                        matches,
                    )
                }
                request.sourcePlatform == Platform.TRAINING_PEAKS &&
                    request.targetPlatform == Platform.INTERVALS &&
                    workout.details.externalData.hasConflictingTrainerRoadId(matches.single().details.externalData) ->
                    skip(workout, SkippedSyncReason.CONFLICTING_TRAINERROAD_ID, matches)
                (
                    if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                        targetRepository.isTrainerRoadWorkoutUpToDate(workout, matches.single())
                    } else {
                        targetRepository.isSyncedWorkoutUpToDate(workout, matches.single(), request.sourcePlatform)
                    }
                ) -> recordMatch(workout)
                else -> toUpdate.add(workout to matches.single())
            }
        }
        val toRemove =
            if (mode == TrainerRoadSyncMode.MIRROR) {
                if (useEventKeys) {
                    val confirmedCancelled = mutableListOf<Workout>()
                    targets.forEach { target ->
                        val eventKey = targetEventKey(target)
                        val sourceId = target.details.externalData.idFor(request.sourcePlatform)
                        val missing =
                            if (eventKey != null) {
                                eventKey !in stableSources
                            } else {
                                !sourceId.isNullOrBlank() && (target.date to sourceId) !in sourceGroups
                            }
                        if (missing) {
                            if (request.sourcePlatform == Platform.TRAINER_ROAD_CALENDAR &&
                                eventKey != null &&
                                sourceId in sourceResult.cancelledEventIds &&
                                stableTargets[eventKey]?.size == 1 &&
                                ambiguousStableTargets[eventKey].isNullOrEmpty() &&
                                eligible(target)
                            ) {
                                confirmedCancelled.add(target)
                            } else {
                                skip(
                                    target,
                                    if (eligible(target)) {
                                        SkippedSyncReason.UNVERIFIED_SOURCE_DELETION
                                    } else {
                                        SkippedSyncReason.PROTECTED_EVENT
                                    },
                                    listOf(target),
                                )
                            }
                        }
                    }
                    confirmedCancelled
                } else if (request.sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
                    targetGroups.filterKeys { it !in sourceGroups }.flatMap { (key, matches) ->
                        if (key.second in sourceResult.cancelledEventIds &&
                            matches.size == 1 &&
                            ambiguousTargetGroups[key].isNullOrEmpty() &&
                            eligible(matches.single())
                        ) {
                            matches
                        } else {
                            matches.forEach { skip(it, SkippedSyncReason.UNVERIFIED_SOURCE_DELETION, listOf(it)) }
                            emptyList()
                        }
                    }
                } else {
                    targetGroups.flatMap { (key, matches) ->
                        when {
                            key in sourceGroups -> emptyList()
                            matches.any {
                                it.details.externalData.trainingPeaksId
                                    ?.let { id -> id in referencedTrainingPeaksSources } == true
                            } -> {
                                matches.forEach { skip(it, SkippedSyncReason.PROTECTED_EVENT, listOf(it)) }
                                emptyList()
                            }
                            ambiguousTargetGroups[key].orEmpty().isNotEmpty() -> {
                                matches.forEach { skip(it, SkippedSyncReason.PROTECTED_EVENT, listOf(it)) }
                                emptyList()
                            }
                            matches.size == 1 && eligible(matches.single()) -> matches
                            else -> {
                                val reason =
                                    if (matches.size >
                                        1
                                    ) {
                                        SkippedSyncReason.DUPLICATE_INTERVALS_ID
                                    } else {
                                        SkippedSyncReason.PROTECTED_EVENT
                                    }
                                matches.forEach { skip(it, reason, listOf(it)) }
                                emptyList()
                            }
                        }
                    }
                }
            } else {
                emptyList()
            }
        if ((toUpdate.map { it.second } + toRemove).any {
                when (request.targetPlatform) {
                    Platform.INTERVALS ->
                        it.details.externalData.intervalsId
                            .isNullOrBlank()
                    Platform.TRAINING_PEAKS ->
                        it.details.externalData.trainingPeaksId
                            .isNullOrBlank()
                    else -> true
                }
            }
        ) {
            throw PlatformException(request.targetPlatform, "A destination workout is missing its ID; no workouts were changed")
        }
        targetRepository.validateSyncedWorkouts(request.sourcePlatform, toCopy + toUpdate.map { it.first })
        if (request.sourcePlatform == Platform.TRAINER_ROAD && request.targetPlatform == Platform.TRAINING_PEAKS) {
            val iterator = toUpdate.iterator()
            while (iterator.hasNext()) {
                val update = iterator.next()
                try {
                    targetRepository.validateSyncedUpdates(request.sourcePlatform, listOf(update))
                } catch (e: TrainerRoadOccurrenceConflictException) {
                    skipped.add(
                        skippedWorkout(
                            request.sourcePlatform,
                            update.first,
                            SkippedSyncReason.CONFLICTING_TRAINERROAD_OCCURRENCE_ID,
                            listOf(update.second),
                            listOf(e.targetActivityId),
                        ),
                    )
                    iterator.remove()
                }
            }
        } else {
            targetRepository.validateSyncedUpdates(request.sourcePlatform, toUpdate)
        }
        return CalendarSyncPlan(
            request.sourcePlatform,
            toCopy,
            toUpdate,
            toRemove,
            matched,
            source.size - selected.size,
            skipped,
            unidentifiedDates.distinct().sorted(),
        )
    }

    fun copyWorkoutsC2L(request: CopyFromCalendarToLibraryRequest): CopyWorkoutsResponse {
        log.info("Received calendar-to-library copy: source={}, target={}", request.sourcePlatform, request.targetPlatform)
        val sourceWorkoutRepository = workoutRepositoryMap[request.sourcePlatform]!!
        val targetWorkoutRepository = workoutRepositoryMap[request.targetPlatform]!!
        val targetPlanRepository = planRepositoryMap[request.targetPlatform]!!

        val allWorkouts = sourceWorkoutRepository.getWorkoutsFromCalendar(request.startDate, request.endDate)
        val filteredWorkouts = allWorkouts.filter { request.types.contains(it.details.type) }

        val newPlan = targetPlanRepository.createLibraryContainer(request.name, request.isPlan, request.startDate)
        targetWorkoutRepository.saveWorkoutsToLibrary(newPlan, filteredWorkouts)
        return CopyWorkoutsResponse(
            filteredWorkouts.size,
            allWorkouts.size - filteredWorkouts.size,
            request.startDate,
            request.endDate,
            newPlan.externalData,
        )
    }

    fun copyWorkoutL2L(request: CopyFromLibraryToLibraryRequest): CopyWorkoutsResponse {
        log.info("Received library-to-library copy: source={}, target={}", request.sourcePlatform, request.targetPlatform)
        val sourceWorkoutRepository = workoutRepositoryMap[request.sourcePlatform]!!
        val targetWorkoutRepository = workoutRepositoryMap[request.targetPlatform]!!

        val workout = sourceWorkoutRepository.getWorkoutFromLibrary(request.workoutExternalData)
        targetWorkoutRepository.saveWorkoutsToLibrary(request.targetLibraryContainer, listOf(workout))
        return CopyWorkoutsResponse(1, 0, LocalDate.now(), LocalDate.now(), request.targetLibraryContainer.externalData)
    }

    fun findWorkoutsByName(
        platform: Platform,
        name: String,
    ): List<WorkoutDetails> {
        log.info("Received workout search: platform={}", platform)
        return workoutRepositoryMap[platform]!!.findWorkoutsFromLibraryByName(name)
    }

    fun deleteWorkoutsFromCalendar(request: DeleteWorkoutRequestDTO) {
        log.info("Received calendar workout deletion: platform={}", request.platform)
        val workoutRepository = workoutRepositoryMap[request.platform]!!
        workoutRepository.deleteWorkoutsFromCalendar(request.startDate, request.endDate)
    }
}
