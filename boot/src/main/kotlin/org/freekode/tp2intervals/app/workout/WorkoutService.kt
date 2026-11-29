package org.freekode.tp2intervals.app.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainerRepository
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.rest.workout.DeleteWorkoutRequestDTO
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.LocalTime

@Service
class WorkoutService(
    workoutRepositories: List<WorkoutRepository>,
    planRepositories: List<LibraryContainerRepository>,
) {
    private val log = LoggerFactory.getLogger(this.javaClass)
    private val workoutRepositoryMap = workoutRepositories.associateBy { it.platform() }
    private val planRepositoryMap = planRepositories.associateBy { it.platform() }
    private val trainerRoadCalendarLock = Any()

    fun validateCalendarRequest(request: CopyFromCalendarToCalendarRequest) {
        if (request.refreshSynced) {
            throw PlatformException(request.targetPlatform, "The old refresh option is no longer supported; select the new removal option explicitly")
        }
        if ((request.removeStaleTrainerRoad || request.trainerRoadSyncMode != null) &&
            !(request.sourcePlatform == Platform.TRAINER_ROAD &&
                request.targetPlatform in listOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)) &&
            !isIntervalsTrainingPeaksPair(request.sourcePlatform, request.targetPlatform)) {
            throw PlatformException(request.targetPlatform, "Calendar reconciliation is supported only between TrainerRoad and its destinations or between Intervals.icu and TrainingPeaks")
        }
        if (request.removeStaleTrainerRoad) {
            throw PlatformException(request.targetPlatform, "The old removal option is no longer supported; select Mirror and allow removal explicitly")
        }
        if (request.trainerRoadSyncMode == TrainerRoadSyncMode.MIRROR && !request.allowStaleRemoval) {
            throw PlatformException(request.targetPlatform, "Mirror mode requires explicit permission to remove stale workouts")
        }
        if (request.startDate > request.endDate) {
            throw PlatformException(request.sourcePlatform, "Start date must not be after end date")
        }
    }

    private fun isIntervalsTrainingPeaksPair(source: Platform, target: Platform) =
        setOf(source, target) == setOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)

    fun copyWorkoutsC2C(request: CopyFromCalendarToCalendarRequest): CopyWorkoutsResponse {
        return if (request.trainerRoadSyncMode != null ||
            (request.sourcePlatform == Platform.TRAINER_ROAD &&
                request.targetPlatform in listOf(Platform.INTERVALS, Platform.TRAINING_PEAKS))) {
            synchronized(trainerRoadCalendarLock) { executeCalendarCopy(request) }
        } else {
            executeCalendarCopy(request)
        }
    }

    private fun executeCalendarCopy(request: CopyFromCalendarToCalendarRequest): CopyWorkoutsResponse {
        log.info("Received calendar sync: source={}, target={}, mode={}",
            request.sourcePlatform, request.targetPlatform, request.trainerRoadSyncMode)
        validateCalendarRequest(request)
        if (request.trainerRoadSyncMode != null) {
            val plan = prepareCalendarSync(request)
            if (request.expectedActions != null && request.expectedActions != plan.actions()) {
                throw PlatformException(request.targetPlatform, "The sync plan changed after preview; preview it again before syncing")
            }
            if (request.trainerRoadSyncMode == TrainerRoadSyncMode.MIRROR && request.expectedActions != null &&
                request.sourcePlatform == Platform.TRAINER_ROAD &&
                request.expectedUnidentifiedActivityDates?.distinct()?.sorted() != plan.unidentifiedActivityDates) {
                throw PlatformException(request.targetPlatform, "The unidentified TrainerRoad activities changed after preview; preview again before syncing")
            }
            val target = workoutRepositoryMap[request.targetPlatform]!!
            if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                target.saveTrainerRoadWorkoutsToCalendar(plan.toCopy)
                plan.toUpdate.forEach { (source, existing) -> target.updateSyncedWorkout(source, existing) }
                plan.toRemove.forEach { target.deleteSyncedWorkout(it) }
            } else {
                target.saveSyncedWorkouts(request.sourcePlatform, plan.toCopy)
                plan.toUpdate.forEach { (source, existing) -> target.updateSyncedWorkout(source, existing, request.sourcePlatform) }
                plan.toRemove.forEach { target.deleteSyncedWorkout(it, request.sourcePlatform) }
            }
            return plan.response(request).also { logSyncResult(request, it) }
        }
        val sourceWorkoutRepository = workoutRepositoryMap[request.sourcePlatform]!!
        val targetWorkoutRepository = workoutRepositoryMap[request.targetPlatform]!!

        val allWorkoutsToSync = sourceWorkoutRepository.getWorkoutsFromCalendar(request.startDate, request.endDate)
        val workoutsMatchingTypes = allWorkoutsToSync.filter { request.types.contains(it.details.type) }
        val filteredOutCount = allWorkoutsToSync.size - workoutsMatchingTypes.size
        var filteredWorkoutsToSync = workoutsMatchingTypes
        val defaultStartTime = request.defaultStartTime?.takeIf { it.isNotBlank() }?.let {
            try {
                LocalTime.parse(it)
            } catch (e: Exception) {
                throw PlatformException(request.targetPlatform, "Invalid default start time: $it")
            }
        }
        filteredWorkoutsToSync = filteredWorkoutsToSync.map {
            it.withStartTime(if (request.sourcePlatform == Platform.TRAINER_ROAD) it.startTime ?: defaultStartTime else defaultStartTime)
        }
        var alreadySyncedCount = 0
        if (request.skipSynced) {
            val plannedWorkouts = if (request.sourcePlatform == Platform.TRAINER_ROAD && request.targetPlatform == Platform.INTERVALS) {
                targetWorkoutRepository.getWorkoutsForReconciliation(request.startDate, request.endDate)
            } else {
                targetWorkoutRepository.getWorkoutsFromCalendar(request.startDate, request.endDate)
            }
            val notSyncedWorkouts = filteredWorkoutsToSync.filter { source ->
                plannedWorkouts.none { target -> target.isSameForSync(source) }
            }
            alreadySyncedCount = filteredWorkoutsToSync.size - notSyncedWorkouts.size
            filteredWorkoutsToSync = notSyncedWorkouts
        }

        if (request.sourcePlatform == Platform.TRAINER_ROAD && request.targetPlatform == Platform.INTERVALS) {
            targetWorkoutRepository.saveTrainerRoadWorkoutsToCalendar(filteredWorkoutsToSync)
        } else {
            targetWorkoutRepository.saveWorkoutsToCalendar(filteredWorkoutsToSync)
        }
        val response = CopyWorkoutsResponse(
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

    private fun logSyncResult(request: CopyFromCalendarToCalendarRequest, response: CopyWorkoutsResponse) {
        log.info(
            "Calendar sync completed: source={}, target={}, mode={}, copied={}, updated={}, removed={}, matched={}, skipped={}, filtered={}",
            request.sourcePlatform, request.targetPlatform, request.trainerRoadSyncMode, response.copied,
            response.updated, response.removed, response.alreadySynced, response.skipped, response.filteredOut,
        )
    }

    fun previewTrainerRoadSync(request: CopyFromCalendarToCalendarRequest): CopyWorkoutsResponse {
        validateCalendarRequest(request)
        if (request.trainerRoadSyncMode == null) {
            throw PlatformException(request.targetPlatform, "A sync mode is required for preview")
        }
        return prepareCalendarSync(request).response(request).also {
            log.debug(
                "Calendar sync preview: source={}, target={}, mode={}, copied={}, updated={}, removed={}, matched={}, skipped={}, filtered={}",
                request.sourcePlatform, request.targetPlatform, request.trainerRoadSyncMode, it.copied,
                it.updated, it.removed, it.alreadySynced, it.skipped, it.filteredOut,
            )
        }
    }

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
            fun action(kind: SyncAction, workout: Workout, target: Workout?, sourceId: String) = SyncPlanAction(
                kind, requireNotNull(workout.date), workout.details.name,
                sourceId.takeIf { sourcePlatform == Platform.TRAINER_ROAD },
                target?.details?.externalData?.intervalsId,
                target?.details?.externalData?.trainingPeaksId,
                sourcePlatform.takeIf { it != Platform.TRAINER_ROAD },
                sourceId.takeIf { sourcePlatform != Platform.TRAINER_ROAD },
            )
            val sourceIds = (toCopy + toUpdate.map { it.first }).associateWith {
                requireNotNull(it.details.externalData.idFor(sourcePlatform))
            }
            val removedIds = toRemove.associateWith {
                requireNotNull(it.details.externalData.idFor(sourcePlatform))
            }
            return (toCopy.map { action(SyncAction.ADD, it, null, sourceIds.getValue(it)) } +
                toUpdate.map { (source, target) -> action(SyncAction.UPDATE, source, target, sourceIds.getValue(source)) } +
                toRemove.map { action(SyncAction.REMOVE, it, it, removedIds.getValue(it)) })
                .sortedWith(compareBy({ it.date }, { it.action }, { it.sourcePlatform }, { it.sourceId }, { it.trainerRoadId }, { it.intervalsId }, { it.trainingPeaksId }))
        }

        fun response(request: CopyFromCalendarToCalendarRequest) = CopyWorkoutsResponse(
            toCopy.size, filteredOut, request.startDate, request.endDate, ExternalData.empty(),
            matchedWorkouts.size, toRemove.size, skippedWorkouts.size, toUpdate.size, actions(), unidentifiedActivityDates, skippedWorkouts,
            matchedWorkouts,
        )
    }

    private fun prepareCalendarSync(request: CopyFromCalendarToCalendarRequest): CalendarSyncPlan {
        val mode = requireNotNull(request.trainerRoadSyncMode)
        val sourceRepository = workoutRepositoryMap[request.sourcePlatform]!!
        val sourceResult = if (request.sourcePlatform == Platform.TRAINER_ROAD) {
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
                it.date == null || it.date !in request.startDate..request.endDate ||
                    it.details.externalData.idFor(request.sourcePlatform).isNullOrBlank() ||
                    (request.sourcePlatform == Platform.TRAINER_ROAD &&
                        (it.details.externalData.trainerRoadId?.toLongOrNull() ?: 0) <= 0)
            }) {
            throw PlatformException(request.sourcePlatform, "The source calendar returned a workout without a valid ID and date; no workouts were changed")
        }
        val startTime = request.defaultStartTime?.takeIf { it.isNotBlank() }?.let {
            try {
                LocalTime.parse(it)
            } catch (e: java.time.format.DateTimeParseException) {
                throw PlatformException(request.targetPlatform, "Invalid default start time: $it")
            }
        }
        val targetRepository = workoutRepositoryMap[request.targetPlatform]!!
        fun eligible(workout: Workout) =
            !workout.protectedFromTrainerRoadSync &&
                if (request.sourcePlatform == Platform.TRAINER_ROAD) targetRepository.hasExplicitTrainerRoadId(workout)
                else targetRepository.hasExplicitSyncId(workout, request.sourcePlatform)
        val targets = targetRepository.getWorkoutsForReconciliation(request.startDate, request.endDate)
        val sourceGroups = source.groupBy { it.date to it.details.externalData.idFor(request.sourcePlatform) }
        val targetGroups = targets
            .filter {
                it.date != null && it.date in request.startDate..request.endDate &&
                    !it.details.externalData.idFor(request.sourcePlatform).isNullOrBlank()
            }
            .groupBy { it.date to it.details.externalData.idFor(request.sourcePlatform) }
        val ambiguousTargetGroups = targets
            .filter { it.date != null && it.date in request.startDate..request.endDate && !eligible(it) }
            .flatMap { target ->
                ExternalData.idsInDescription(request.sourcePlatform, target.details.description)
                    .map { id -> (target.date to id) to target }
            }
            .groupBy({ it.first }, { it.second })
        val toCopy = mutableListOf<Workout>()
        val toUpdate = mutableListOf<Pair<Workout, Workout>>()
        val matched = mutableListOf<MatchedSyncWorkout>()
        val skipped = mutableListOf<SkippedSyncWorkout>()
        fun skip(workout: Workout, reason: SkippedSyncReason, matchingTargets: List<Workout>) {
            skipped.add(SkippedSyncWorkout(
                requireNotNull(workout.date), workout.details.name,
                workout.details.externalData.idFor(request.sourcePlatform),
                matchingTargets.mapNotNull { it.details.externalData.intervalsId },
                reason,
                matchingTargets.mapNotNull { it.details.externalData.trainingPeaksId },
                request.sourcePlatform.takeIf { it != Platform.TRAINER_ROAD },
                workout.details.externalData.idFor(request.sourcePlatform).takeIf { request.sourcePlatform != Platform.TRAINER_ROAD },
            ))
        }
        fun recordMatch(workout: Workout) {
            matched.add(MatchedSyncWorkout(
                requireNotNull(workout.date), workout.details.name,
                workout.details.externalData.trainerRoadId.takeIf { request.sourcePlatform == Platform.TRAINER_ROAD },
                request.sourcePlatform.takeIf { it != Platform.TRAINER_ROAD },
                workout.details.externalData.idFor(request.sourcePlatform).takeIf { request.sourcePlatform != Platform.TRAINER_ROAD },
            ))
        }
        val selected = source.filter { it.details.type in request.types }
        for (sourceWorkout in selected) {
            val workout = sourceWorkout.withStartTime(sourceWorkout.startTime ?: startTime)
            val sourceId = requireNotNull(workout.details.externalData.idFor(request.sourcePlatform))
            val key = workout.date to sourceId
            val matches = targetGroups[key].orEmpty()
            val ambiguousMatches = ambiguousTargetGroups[key].orEmpty()
            when {
                workout.protectedFromTrainerRoadSync -> skip(workout, SkippedSyncReason.PROTECTED_EVENT, matches)
                sourceGroups.getValue(key).size != 1 -> skip(
                    workout,
                    if (request.sourcePlatform == Platform.TRAINER_ROAD) SkippedSyncReason.DUPLICATE_TRAINERROAD_ID
                    else SkippedSyncReason.DUPLICATE_SOURCE_ID,
                    matches,
                )
                ambiguousMatches.isNotEmpty() -> skip(workout, SkippedSyncReason.PROTECTED_EVENT,
                    (matches + ambiguousMatches).distinctBy { it.details.externalData })
                matches.size > 1 -> skip(workout, SkippedSyncReason.DUPLICATE_INTERVALS_ID, matches)
                matches.isEmpty() -> toCopy.add(workout)
                mode == TrainerRoadSyncMode.ADD_MISSING -> recordMatch(workout)
                !eligible(matches.single()) -> skip(workout, SkippedSyncReason.PROTECTED_EVENT, matches)
                request.sourcePlatform == Platform.TRAINING_PEAKS && request.targetPlatform == Platform.INTERVALS &&
                    workout.details.externalData.hasConflictingTrainerRoadId(matches.single().details.externalData) ->
                    skip(workout, SkippedSyncReason.CONFLICTING_TRAINERROAD_ID, matches)
                (if (request.sourcePlatform == Platform.TRAINER_ROAD) {
                    targetRepository.isTrainerRoadWorkoutUpToDate(workout, matches.single())
                } else {
                    targetRepository.isSyncedWorkoutUpToDate(workout, matches.single(), request.sourcePlatform)
                }) -> recordMatch(workout)
                else -> toUpdate.add(workout to matches.single())
            }
        }
        val toRemove = if (mode == TrainerRoadSyncMode.MIRROR) {
            targetGroups.flatMap { (key, matches) ->
                when {
                    key in sourceGroups -> emptyList()
                    ambiguousTargetGroups[key].orEmpty().isNotEmpty() -> {
                        matches.forEach { skip(it, SkippedSyncReason.PROTECTED_EVENT, listOf(it)) }
                        emptyList()
                    }
                    matches.size == 1 && eligible(matches.single()) -> matches
                    else -> {
                        val reason = if (matches.size > 1) SkippedSyncReason.DUPLICATE_INTERVALS_ID else SkippedSyncReason.PROTECTED_EVENT
                        matches.forEach { skip(it, reason, listOf(it)) }
                        emptyList()
                    }
                }
            }
        } else emptyList()
        if ((toUpdate.map { it.second } + toRemove).any {
                when (request.targetPlatform) {
                    Platform.INTERVALS -> it.details.externalData.intervalsId.isNullOrBlank()
                    Platform.TRAINING_PEAKS -> it.details.externalData.trainingPeaksId.isNullOrBlank()
                    else -> true
                }
            }) {
            throw PlatformException(request.targetPlatform, "A destination workout is missing its ID; no workouts were changed")
        }
        targetRepository.validateSyncedWorkouts(request.sourcePlatform, toCopy + toUpdate.map { it.first })
        targetRepository.validateSyncedUpdates(request.sourcePlatform, toUpdate)
        return CalendarSyncPlan(request.sourcePlatform, toCopy, toUpdate, toRemove, matched, source.size - selected.size, skipped, unidentifiedDates.distinct().sorted())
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
            newPlan.externalData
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

    fun findWorkoutsByName(platform: Platform, name: String): List<WorkoutDetails> {
        log.info("Received workout search: platform={}", platform)
        return workoutRepositoryMap[platform]!!.findWorkoutsFromLibraryByName(name)
    }

    fun deleteWorkoutsFromCalendar(request: DeleteWorkoutRequestDTO) {
        log.info("Received calendar workout deletion: platform={}", request.platform)
        val workoutRepository = workoutRepositoryMap[request.platform]!!
        workoutRepository.deleteWorkoutsFromCalendar(request.startDate, request.endDate)
    }
}
