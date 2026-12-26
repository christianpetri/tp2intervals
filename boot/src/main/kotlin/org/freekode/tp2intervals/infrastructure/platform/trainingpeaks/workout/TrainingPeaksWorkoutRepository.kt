package org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutDetails.CalendarMetrics
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.CatchFeignException
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.TrainerRoadOccurrenceConflictException
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.TrainingPeaksApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.TrainingPeaksReconciliationApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration.TrainingPeaksConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.library.TPWorkoutLibraryRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.plan.TrainingPeaksPlanCoachApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.plan.TrainingPeaksPlanRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.user.TrainingPeaksUserRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.structure.ToTPStructureConverter
import org.freekode.tp2intervals.infrastructure.utils.Date
import org.slf4j.LoggerFactory
import org.springframework.cache.annotation.CacheConfig
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

@CacheConfig(cacheNames = ["tpWorkoutsCache"])
@Repository
class TrainingPeaksWorkoutRepository(
    private val trainingPeaksApiClient: TrainingPeaksApiClient,
    private val trainingPeaksPlanCoachApiClient: TrainingPeaksPlanCoachApiClient,
    private val tpToWorkoutConverter: TPToWorkoutConverter,
    private val trainingPeaksPlanRepository: TrainingPeaksPlanRepository,
    private val trainingPeaksUserRepository: TrainingPeaksUserRepository,
    private val tpWorkoutLibraryRepository: TPWorkoutLibraryRepository,
    private val tpAttachmentService: TPAttachmentService,
    private val trainingPeaksConfigurationRepository: TrainingPeaksConfigurationRepository,
    private val objectMapper: ObjectMapper,
    private val reconciliationApiClient: TrainingPeaksReconciliationApiClient,
) : WorkoutRepository {
    private val log = LoggerFactory.getLogger(this.javaClass)

    override fun platform() = Platform.TRAINING_PEAKS

    override fun calendarAccountId(): String = trainingPeaksUserRepository.getUser().userId

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun getWorkoutLocation(id: String): LocalDate? {
        val data =
            try {
                reconciliationApiClient.getWorkout(calendarAccountId(), id)
            } catch (e: feign.FeignException.NotFound) {
                return null
            }
        val workout = toReconciliationWorkout(data)
        if (workout.details.externalData.trainingPeaksId != id || workout.date == null) {
            throw PlatformException(Platform.TRAINING_PEAKS, "The linked workout could not be verified")
        }
        return workout.date
    }

    override fun createCopyOnceWorkout(
        sourcePlatform: Platform,
        workout: Workout,
    ): String {
        val accountId = calendarAccountId()
        val response = reconciliationApiClient.createWorkout(accountId, createRequest(accountId, workout, sourcePlatform))
        return response.path("workoutId").asText().takeIf { (it.toLongOrNull() ?: 0) > 0 }
            ?: throw PlatformException(Platform.TRAINING_PEAKS, "TrainingPeaks did not confirm the workout ID; review before retrying")
    }

    override fun appendCopyOnceMarker(
        workout: Workout,
        marker: CopyOnceMarker,
    ) {
        val id =
            workout.details.externalData.trainingPeaksId
                ?: throw PlatformException(Platform.TRAINING_PEAKS, "Cannot record a copy without a workout ID")
        val accountId = calendarAccountId()
        val current = reconciliationApiClient.getWorkout(accountId, id)
        val currentWorkout = toReconciliationWorkout(current)
        if (currentWorkout.protectedFromTrainerRoadSync ||
            currentWorkout.date != workout.date ||
            currentWorkout.details.externalData.trainingPeaksId != id ||
            currentWorkout.details.description != workout.details.description
        ) {
            throw PlatformException(Platform.TRAINING_PEAKS, "The source workout changed; review before retrying")
        }
        val description =
            listOfNotNull(
                currentWorkout.details.description?.takeIf { it.isNotEmpty() },
                marker.toString(),
            ).joinToString("\n")
        current.put("description", description)
        val response = reconciliationApiClient.updateWorkout(accountId, id, current)
        val verified = reconciliationApiClient.getWorkout(accountId, id)
        if (response.path("workoutId").asText() != id || verified.path("description").asText() != description) {
            throw PlatformException(Platform.TRAINING_PEAKS, "Could not verify the source copy record; review before retrying")
        }
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun saveWorkoutsToCalendar(workouts: List<Workout>) {
        workouts.forEach { saveWorkoutToCalendar(it) }
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun saveTrainerRoadWorkoutsToCalendar(workouts: List<Workout>) {
        if (workouts.any {
                it.date == null ||
                    (
                        it.details.externalData.trainerRoadId
                            ?.toLongOrNull() ?: 0
                    ) <= 0
            }
        ) {
            throw PlatformException(Platform.TRAINER_ROAD, "Cannot save a workout without a valid TrainerRoad ID and date")
        }
        val userId = trainingPeaksUserRepository.getUser().userId
        val requests = workouts.map { createRequest(userId, it) }
        requests.forEach { request ->
            val result = reconciliationApiClient.createWorkout(userId, request)
            if ((result.path("workoutId").asText().toLongOrNull() ?: 0) <= 0) {
                throw PlatformException(
                    Platform.TRAINING_PEAKS,
                    "TrainingPeaks did not confirm the workout ID; check the calendar before retrying",
                )
            }
        }
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun saveSyncedWorkouts(
        sourcePlatform: Platform,
        workouts: List<Workout>,
    ) {
        if (sourcePlatform == Platform.TRAINER_ROAD) {
            saveTrainerRoadWorkoutsToCalendar(workouts)
            return
        }
        if (workouts.any {
                it.date == null ||
                    it.details.externalData
                        .idFor(sourcePlatform)
                        .isNullOrBlank()
            }
        ) {
            throw PlatformException(sourcePlatform, "Cannot save a workout without a source ID and date")
        }
        val userId = trainingPeaksUserRepository.getUser().userId
        val requests = workouts.map { createRequest(userId, it, sourcePlatform) }
        requests.forEach { request ->
            val result = reconciliationApiClient.createWorkout(userId, request)
            val id = result.path("workoutId").asText()
            if ((id.toLongOrNull() ?: 0) <= 0) {
                throw PlatformException(
                    Platform.TRAINING_PEAKS,
                    "TrainingPeaks did not confirm the workout ID; check the calendar before retrying",
                )
            }
            if (sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
                verifyCalendarMetrics(userId, id, request)
            }
        }
    }

    override fun validateSyncedWorkouts(
        sourcePlatform: Platform,
        workouts: List<Workout>,
    ) {
        workouts.forEach { createRequest("", it, sourcePlatform) }
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun validateSyncedUpdates(
        sourcePlatform: Platform,
        updates: List<Pair<Workout, Workout>>,
    ) {
        if (updates.isEmpty()) return
        val userId = trainingPeaksUserRepository.getUser().userId
        updates.forEach { (source, target) -> validateSyncedUpdate(userId, source, target, sourcePlatform) }
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun getWorkoutsForReconciliation(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout> {
        val userId = trainingPeaksUserRepository.getUser().userId
        return reconciliationApiClient
            .getWorkouts(userId, startDate.toString(), endDate.toString())
            .map { toReconciliationWorkout(it) }
    }

    override fun hasExplicitTrainerRoadId(workout: Workout): Boolean = hasExplicitSyncId(workout, Platform.TRAINER_ROAD)

    override fun hasExplicitSyncId(
        workout: Workout,
        sourcePlatform: Platform,
    ): Boolean =
        !workout.protectedFromTrainerRoadSync &&
            (
                if (sourcePlatform == Platform.TRAINER_ROAD) {
                    workout.details.externalData.hasClearTrainerRoadId(workout.details.description)
                } else {
                    workout.details.externalData.hasClearId(sourcePlatform, workout.details.description)
                }
            ) &&
            !ExternalData.hasAmbiguousMetadata(workout.details.description)

    override fun isTrainerRoadWorkoutUpToDate(
        source: Workout,
        target: Workout,
    ): Boolean = isSyncedWorkoutUpToDate(source, target, Platform.TRAINER_ROAD)

    override fun isSyncedWorkoutUpToDate(
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ): Boolean {
        if (source.date != target.date ||
            source.details.externalData.idFor(sourcePlatform) != target.details.externalData.idFor(sourcePlatform) ||
            !hasExplicitSyncId(target, sourcePlatform)
        ) {
            log.debug("TrainingPeaks sync comparison differs: identity or date")
            return false
        }
        val expected =
            createRequest(
                trainingPeaksUserRepository.getUser().userId,
                preserveIntervalsIdentity(source, target, sourcePlatform),
                sourcePlatform,
            )
        val targetStructure = target.structure?.let { ToTPStructureConverter.toStructureString(objectMapper, it) }
        val difference =
            when {
                expected.title != target.details.name -> "title"
                expected.workoutTypeValueId != TPTrainingTypeMapper.getByType(target.details.type) -> "workout type"
                normalizeDescription(expected.description, sourcePlatform) !=
                    normalizeDescription(target.details.description, sourcePlatform) -> "description"
                source.details.duration?.toMinutes() != target.details.duration?.toMinutes() -> "duration"
                (sourcePlatform != Platform.TRAINER_ROAD_CALENDAR || expected.tssPlanned != null) &&
                    expected.tssPlanned?.toDouble() !=
                    (target.details.calendarMetrics?.tss ?: target.details.load?.toDouble()) -> "planned TSS"
                expected.ifPlanned != null &&
                    expected.ifPlanned != target.details.calendarMetrics?.intensityFactor -> "planned IF"
                expected.energyPlanned != null &&
                    expected.energyPlanned != target.details.calendarMetrics?.energyKj -> "planned energy"
                source.startTime != null && source.startTime != target.startTime -> "planned time"
                expected.structure != targetStructure -> "structure"
                else -> null
            }
        if (difference != null) log.debug("TrainingPeaks sync comparison differs: {}", difference)
        return difference == null
    }

    private fun normalizeDescription(
        description: String?,
        sourcePlatform: Platform,
    ): String {
        if (CopyOnceMarker.parseDescription(description) == null) {
            throw PlatformException(Platform.TRAINING_PEAKS, "The workout has an invalid copy record; review it before syncing")
        }
        val content = CopyOnceMarker.withoutMarkers(description)
        val normalized =
            content
                .orEmpty()
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .lines()
                .joinToString("\n") { it.trim() }
                .trim()
                .replace(Regex("\n{3,}"), "\n\n")
        return if (sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
            normalized.replace(Regex(" {2,}"), " ")
        } else {
            normalized
        }
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun updateSyncedWorkout(
        source: Workout,
        target: Workout,
    ) {
        updateSyncedWorkout(source, target, Platform.TRAINER_ROAD)
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun updateSyncedWorkout(
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ) {
        val userId = trainingPeaksUserRepository.getUser().userId
        val (current, request) = validateSyncedUpdate(userId, source, target, sourcePlatform)
        val id = requireNotNull(target.details.externalData.trainingPeaksId)
        val fields = objectMapper.valueToTree<ObjectNode>(request)
        listOf("title", "workoutTypeValueId", "description", "totalTimePlanned", "tssPlanned", "structure").forEach { field ->
            if (field == "tssPlanned" && sourcePlatform == Platform.TRAINER_ROAD_CALENDAR && request.tssPlanned == null) {
                return@forEach
            }
            current.set<com.fasterxml.jackson.databind.JsonNode>(field, fields.get(field) ?: objectMapper.nullNode())
        }
        if (sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
            listOf("ifPlanned", "energyPlanned").forEach { field ->
                fields.get(field)?.takeUnless { it.isNull }?.let {
                    current.set<com.fasterxml.jackson.databind.JsonNode>(field, it)
                }
            }
        }
        source.startTime?.let {
            current.put("startTimePlanned", requireNotNull(source.date).atTime(it).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
        }
        val result = reconciliationApiClient.updateWorkout(userId, id, current)
        if (result.path("workoutId").asText() != id) {
            throw PlatformException(
                Platform.TRAINING_PEAKS,
                "TrainingPeaks did not confirm the workout update; check the calendar before retrying",
            )
        }
        if (sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
            verifyCalendarMetrics(userId, id, request)
        }
    }

    private fun verifyCalendarMetrics(
        userId: String,
        id: String,
        request: CreateTPWorkoutRequestDTO,
    ) {
        val expected =
            mapOf(
                "tssPlanned" to request.tssPlanned?.toDouble(),
                "ifPlanned" to request.ifPlanned,
                "energyPlanned" to request.energyPlanned,
            ).filterValues { it != null }
        if (expected.isEmpty()) return
        val saved = reconciliationApiClient.getWorkout(userId, id)
        if (expected.any { (field, value) -> !saved.path(field).isNumber || saved.path(field).asDouble() != value }) {
            throw PlatformException(
                Platform.TRAINING_PEAKS,
                "TrainingPeaks did not retain all planned metrics; check the workout before retrying",
            )
        }
    }

    private fun validateSyncedUpdate(
        userId: String,
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ): Pair<ObjectNode, CreateTPWorkoutRequestDTO> {
        val id =
            target.details.externalData.trainingPeaksId
                ?: throw PlatformException(Platform.TRAINING_PEAKS, "Cannot update a workout without a TrainingPeaks ID")
        val sourceId = source.details.externalData.idFor(sourcePlatform)
        val current = reconciliationApiClient.getWorkout(userId, id)
        val fresh = toReconciliationWorkout(current)
        if (sourceId.isNullOrBlank() ||
            !hasExplicitSyncId(fresh, sourcePlatform) ||
            fresh.date != source.date ||
            fresh.details.externalData.idFor(sourcePlatform) != sourceId ||
            fresh.details.externalData.trainingPeaksId != id
        ) {
            throw PlatformException(Platform.TRAINING_PEAKS, "The workout changed or was completed; preview again before syncing")
        }
        if (sourcePlatform == Platform.TRAINER_ROAD &&
            source.details.externalData.hasConflictingTrainerRoadActivityId(fresh.details.externalData)
        ) {
            throw TrainerRoadOccurrenceConflictException(requireNotNull(fresh.details.externalData.trainerRoadActivityId))
        }
        if (source.structure == null && fresh.structure != null) {
            throw PlatformException(
                Platform.TRAINING_PEAKS,
                "The source workout has no convertible structure; existing TrainingPeaks steps were preserved",
            )
        }
        val workout = preserveIntervalsIdentity(source, fresh, sourcePlatform)
        val request = createRequest(userId, workout, sourcePlatform)
        request.description = CopyOnceMarker.preserveMarkers(request.description, fresh.details.description)
            ?: throw PlatformException(Platform.TRAINING_PEAKS, "The workout has an invalid copy record; review it before syncing")
        return current to request
    }

    private fun preserveIntervalsIdentity(
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ): Workout {
        if (sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
            val sourceData = source.details.externalData
            val targetData = target.details.externalData

            fun preserve(
                sourceId: String?,
                targetId: String?,
                clear: Boolean,
            ): String? {
                if (targetId != null && (!clear || (sourceId != null && sourceId != targetId))) {
                    throw PlatformException(
                        Platform.TRAINING_PEAKS,
                        "The workout has a conflicting or unclear linked ID; review it before syncing",
                    )
                }
                return sourceId ?: targetId
            }
            val data =
                sourceData.copy(
                    intervalsId =
                        preserve(
                            sourceData.intervalsId,
                            targetData.intervalsId,
                            targetData.hasClearId(Platform.INTERVALS, target.details.description),
                        ),
                    trainerRoadId =
                        preserve(
                            sourceData.trainerRoadId,
                            targetData.trainerRoadId,
                            targetData.hasClearTrainerRoadId(target.details.description),
                        ),
                    trainerRoadActivityId =
                        preserve(
                            sourceData.trainerRoadActivityId,
                            targetData.trainerRoadActivityId,
                            targetData.hasClearTrainerRoadActivityId(target.details.description),
                        ),
                )
            return source.copy(details = source.details.copy(externalData = data))
        }
        if (sourcePlatform != Platform.TRAINER_ROAD) return source
        val targetData = target.details.externalData
        val sourceData = source.details.externalData
        val activityId = sourceData.trainerRoadActivityId ?: targetData.trainerRoadActivityId
        val intervalsId = targetData.intervalsId
        if (intervalsId == null) {
            return source.copy(details = source.details.copy(externalData = sourceData.copy(trainerRoadActivityId = activityId)))
        }
        val sourceId = sourceData.intervalsId
        if (!targetData.hasClearId(Platform.INTERVALS, target.details.description) ||
            (sourceId != null && sourceId != intervalsId)
        ) {
            throw PlatformException(
                Platform.TRAINING_PEAKS,
                "The workout has a conflicting or unclear Intervals.icu ID; review it before syncing",
            )
        }
        return source.copy(
            details =
                source.details.copy(
                    externalData = sourceData.copy(intervalsId = intervalsId, trainerRoadActivityId = activityId),
                ),
        )
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun deleteSyncedWorkout(workout: Workout) {
        deleteSyncedWorkout(workout, Platform.TRAINER_ROAD)
    }

    @CatchFeignException(platform = Platform.TRAINING_PEAKS)
    override fun deleteSyncedWorkout(
        workout: Workout,
        sourcePlatform: Platform,
    ) {
        val userId = trainingPeaksUserRepository.getUser().userId
        val id =
            workout.details.externalData.trainingPeaksId
                ?: throw PlatformException(Platform.TRAINING_PEAKS, "Cannot delete a workout without a TrainingPeaks ID")
        val fresh = toReconciliationWorkout(reconciliationApiClient.getWorkout(userId, id))
        val sourceId = workout.details.externalData.idFor(sourcePlatform)
        if (sourceId.isNullOrBlank() ||
            !hasExplicitSyncId(fresh, sourcePlatform) ||
            fresh.date != workout.date ||
            fresh.details.externalData.idFor(sourcePlatform) != sourceId ||
            fresh.details.externalData.trainingPeaksId != id
        ) {
            throw PlatformException(Platform.TRAINING_PEAKS, "The workout changed or was completed; preview again before syncing")
        }
        if (reconciliationApiClient.deleteWorkout(userId, id) != true) {
            throw PlatformException(Platform.TRAINING_PEAKS, "TrainingPeaks did not confirm deletion; check the calendar before retrying")
        }
    }

    private fun toReconciliationWorkout(data: ObjectNode): Workout {
        val dto = objectMapper.treeToValue(data, TPWorkoutCalendarResponseDTO::class.java)
        val workout = tpToWorkoutConverter.toWorkout(dto)
        val completed = data.get("completed")
        val actualFields = listOf("totalTime", "startTime", "distance", "tssActual", "calories", "powerAverage")
        val otherActualFields =
            listOf(
                "heartRateMinimum",
                "heartRateMaximum",
                "heartRateAverage",
                "velocityAverage",
                "velocityMaximum",
                "normalizedSpeedActual",
                "normalizedPowerActual",
                "powerMaximum",
                "energy",
                "elevationGain",
                "elevationLoss",
                "elevationMinimum",
                "elevationAverage",
                "elevationMaximum",
                "torqueAverage",
                "torqueMaximum",
                "tempMin",
                "tempAvg",
                "tempMax",
                "cadenceAverage",
                "cadenceMaximum",
                "rpe",
                "feeling",
            )
        val plannedTime = data.get("startTimePlanned")
        var plannedTimeKnown = plannedTime != null
        val plannedDateTime =
            when {
                plannedTime == null || plannedTime.isNull -> null
                !plannedTime.isTextual -> {
                    plannedTimeKnown = false
                    null
                }
                else ->
                    try {
                        LocalDateTime.parse(plannedTime.asText(), DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    } catch (e: DateTimeParseException) {
                        plannedTimeKnown = false
                        null
                    }
            }
        if (plannedDateTime != null && plannedDateTime.toLocalDate() != workout.date) plannedTimeKnown = false
        val protected =
            completed == null ||
                (!completed.isNull && (!completed.isBoolean || completed.asBoolean())) ||
                actualFields.any { !data.has(it) || !data.get(it).isNull } ||
                otherActualFields.any { data.hasNonNull(it) } ||
                !plannedTimeKnown ||
                (dto.structure?.structure?.isNotEmpty() == true && workout.structure == null)

        fun numericField(name: String): Double? = data.get(name)?.takeIf { it.isNumber }?.asDouble()
        val metrics =
            if (workout.details.externalData.trainerRoadCalendarId != null) {
                CalendarMetrics(numericField("tssPlanned"), numericField("ifPlanned"), numericField("energyPlanned"))
            } else {
                null
            }
        return workout.copy(
            details = workout.details.copy(description = dto.description, calendarMetrics = metrics),
            startTime = plannedDateTime?.toLocalTime(),
            protectedFromTrainerRoadSync = protected,
        )
    }

    private fun createRequest(
        userId: String,
        workout: Workout,
        sourcePlatform: Platform = Platform.TRAINER_ROAD,
    ): CreateTPWorkoutRequestDTO {
        val structure = workout.structure?.let { ToTPStructureConverter.toStructureString(objectMapper, it) }
        val descriptionWithoutMarker = descriptionWithoutExternalDataMarker(workout)
        val externalData = workout.details.externalData.copy(trainingPeaksId = null)
        return CreateTPWorkoutRequestDTO.planWorkout(userId, workout, structure).apply {
            if (sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
                workout.details.calendarMetrics?.let { metrics ->
                    tssPlanned = metrics.tss ?: tssPlanned
                    ifPlanned = metrics.intensityFactor
                    energyPlanned = metrics.energyKj
                }
            }
            description =
                listOfNotNull(
                    descriptionWithoutMarker.takeIf { it.isNotBlank() },
                    externalData.toSimpleString(),
                ).joinToString("\n\n")
            val requestDescription = description.orEmpty()
            val markerIsClear = hasClearPlatformId(externalData, sourcePlatform, requestDescription)
            val metadataIsClear =
                listOf(Platform.TRAINING_PEAKS, Platform.INTERVALS, Platform.TRAINER_ROAD, Platform.TRAINER_ROAD_CALENDAR).all { platform ->
                    val id = externalData.idFor(platform)
                    val describedIds = ExternalData.idsInDescription(platform, requestDescription)
                    (id == null && describedIds.isEmpty()) ||
                        (id != null && describedIds == setOf(id) && hasClearPlatformId(externalData, platform, requestDescription))
                }
            if (!markerIsClear || !metadataIsClear) {
                throw PlatformException(
                    Platform.TRAINING_PEAKS,
                    "Cannot sync a workout whose description conflicts with the ${sourcePlatform.title} ID marker",
                )
            }
            startTimePlanned =
                workout.startTime?.let {
                    requireNotNull(workout.date).atTime(it).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                }
        }
    }

    private fun descriptionWithoutExternalDataMarker(workout: Workout): String {
        val description = workout.details.description.orEmpty()
        return workout.details.externalData.descriptionWithoutMetadata(description)
            ?: throw PlatformException(Platform.TRAINING_PEAKS, "Cannot sync a workout with malformed or conflicting external ID markers")
    }

    private fun hasClearPlatformId(
        externalData: ExternalData,
        platform: Platform,
        description: String,
    ): Boolean =
        if (platform == Platform.TRAINER_ROAD) {
            externalData.hasClearTrainerRoadId(description)
        } else {
            externalData.hasClearId(platform, description)
        }

    @Cacheable(key = "#libraryContainer.externalData.trainingPeaksId")
    override fun getWorkoutsFromLibrary(libraryContainer: LibraryContainer): List<Workout> {
        val user = trainingPeaksUserRepository.getUser()
        return if (libraryContainer.isPlan) {
            if (user.isAthlete) {
                getWorkoutsFromTPPlan(libraryContainer)
            } else {
                getWorkoutsFromTPCoachPlan(libraryContainer)
            }
        } else {
            getWorkoutsFromTPLibrary(libraryContainer)
        }
    }

    private fun getWorkoutsFromTPCoachPlan(libraryContainer: LibraryContainer): List<Workout> {
        val planWorkouts =
            trainingPeaksPlanCoachApiClient.getPlanWorkouts(
                libraryContainer.externalData.trainingPeaksId!!,
                libraryContainer.startDate.minusYears(10).toString(),
                libraryContainer.startDate.plusYears(2).toString(),
            )
        val planNotes =
            trainingPeaksPlanCoachApiClient.getPlanNotes(
                libraryContainer.externalData.trainingPeaksId,
                libraryContainer.startDate.minusYears(10).toString(),
                libraryContainer.startDate.plusYears(2).toString(),
            )

        val workouts =
            planWorkouts.map {
                tpToWorkoutConverter.toWorkout(it)
            }

        val notes = planNotes.map { tpToWorkoutConverter.toWorkout(it) }
        return workouts + notes
    }

    override fun getWorkoutsFromCalendar(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout> {
        val userId = trainingPeaksUserRepository.getUser().userId
        val tpWorkouts = trainingPeaksApiClient.getWorkouts(userId, startDate.toString(), endDate.toString())

        val noteEndDate = getNoteEndDateForFilter(startDate, endDate)
        val tpNotes = trainingPeaksApiClient.getNotes(userId, startDate.toString(), noteEndDate.toString())
        val workouts =
            tpWorkouts.map {
                val attachments = tpAttachmentService.getAttachments(userId, it.id)
                tpToWorkoutConverter.toWorkout(it, attachments)
            }

        val notes = tpNotes.map { tpToWorkoutConverter.toWorkout(it) }
        return workouts + notes
    }

    override fun findWorkoutsFromLibraryByName(name: String): List<WorkoutDetails> =
        tpWorkoutLibraryRepository
            .getAllWorkouts()
            .map { it.details }
            .filter { it.name.contains(name) }

    override fun getWorkoutFromLibrary(externalData: ExternalData): Workout =
        tpWorkoutLibraryRepository
            .getAllWorkouts()
            .find {
                val data = it.details.externalData
                when {
                    externalData.trainingPeaksId != null -> externalData.trainingPeaksId == data.trainingPeaksId
                    externalData.intervalsId != null -> externalData.intervalsId == data.intervalsId
                    externalData.trainerRoadId != null -> externalData.trainerRoadId == data.trainerRoadId
                    else -> false
                }
            }!!

    override fun saveWorkoutsToLibrary(
        libraryContainer: LibraryContainer,
        workouts: List<Workout>,
    ): Unit = throw PlatformException(Platform.TRAINING_PEAKS, "TP doesn't support workout creation")

    override fun deleteWorkoutsFromCalendar(
        startDate: LocalDate,
        endDate: LocalDate,
    ) {
        val userId = trainingPeaksUserRepository.getUser().userId
        getWorkoutsFromCalendar(startDate, endDate).forEach {
            trainingPeaksApiClient.deleteWorkout(userId, it.details.externalData.trainingPeaksId!!)
        }
    }

    private fun saveWorkoutToCalendar(workout: Workout) {
        val createRequest: CreateTPWorkoutRequestDTO
        val structureStr =
            if (workout.structure !=
                null
            ) {
                ToTPStructureConverter.toStructureString(objectMapper, workout.structure)
            } else {
                null
            }
        val athleteId = trainingPeaksUserRepository.getUser().userId
        createRequest =
            CreateTPWorkoutRequestDTO.planWorkout(
                athleteId,
                workout,
                structureStr,
            )
        trainingPeaksApiClient.createAndPlanWorkout(athleteId, createRequest)
    }

    private fun getWorkoutsFromTPPlan(libraryContainer: LibraryContainer): List<Workout> {
        val planId = libraryContainer.externalData.trainingPeaksId!!
        val planStartDateShift = trainingPeaksConfigurationRepository.getConfiguration().planDaysShift
        val planStartDate = Date.thisMonday()
        val planApplyDate = planStartDate.plusDays(planStartDateShift)
        val response = trainingPeaksPlanRepository.applyPlan(planId, planApplyDate)

        try {
            val planEndDate = response.endDate.toLocalDate()

            val workouts =
                getWorkoutsFromCalendar(planApplyDate, planEndDate).map {
                    it.withDate(it.date!!.minusDays(planStartDateShift))
                }
            return workouts
        } catch (e: Exception) {
            throw e
        } finally {
            trainingPeaksPlanRepository.removeAppliedPlan(response.appliedPlanId)
        }
    }

    private fun getWorkoutsFromTPLibrary(library: LibraryContainer): List<Workout> =
        tpWorkoutLibraryRepository.getLibraryWorkouts(library.externalData.trainingPeaksId!!)

    private fun getNoteEndDateForFilter(
        startDate: LocalDate,
        endDate: LocalDate,
    ): LocalDate = if (startDate == endDate) endDate.plusDays(1) else endDate
}
