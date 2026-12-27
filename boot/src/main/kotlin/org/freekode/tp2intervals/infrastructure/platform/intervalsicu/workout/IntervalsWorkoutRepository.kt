package org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.freekode.tp2intervals.domain.workout.CopyOnceCalendarNote
import org.freekode.tp2intervals.domain.workout.CopyOnceDestinationEvent
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.SourceEventKey
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.CatchFeignException
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.IntervalsApiClient
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.IntervalsEventLookupClient
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfigurationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
class IntervalsWorkoutRepository(
    private val intervalsApiClient: IntervalsApiClient,
    private val intervalsConfigurationRepository: IntervalsConfigurationRepository,
    private val intervalsEventLookupClient: IntervalsEventLookupClient? = null,
) : WorkoutRepository {
    private val log = LoggerFactory.getLogger(this.javaClass)
    private val maxWorkoutsToSave = 10

    override fun platform() = Platform.INTERVALS

    override fun calendarAccountId(): String = intervalsConfigurationRepository.getConfiguration().athleteId

    override fun calendarTimeZone() = intervalsConfigurationRepository.calendarTimeZone()

    @CatchFeignException(platform = Platform.INTERVALS)
    override fun getWorkoutLocation(id: String): LocalDate? {
        val client =
            intervalsEventLookupClient
                ?: throw PlatformException(Platform.INTERVALS, "The event lookup service is unavailable")
        val event =
            try {
                client.getEvent(calendarAccountId(), id)
            } catch (e: feign.FeignException.NotFound) {
                return null
            }
        if (event.id.toString() != id || !event.isWorkout()) {
            throw PlatformException(Platform.INTERVALS, "The linked event could not be verified")
        }
        return event.start_date_local.toLocalDate()
    }

    @CatchFeignException(platform = Platform.INTERVALS)
    override fun getCopyOnceNote(id: String): CopyOnceCalendarNote? {
        val client =
            intervalsEventLookupClient
                ?: throw PlatformException(Platform.INTERVALS, "The event lookup service is unavailable")
        val event =
            try {
                client.getEvent(calendarAccountId(), id)
            } catch (e: feign.FeignException.NotFound) {
                return null
            }
        if (event.id.toString() != id || event.category != "NOTE") {
            throw PlatformException(Platform.INTERVALS, "The move note could not be verified")
        }
        return CopyOnceCalendarNote(id, event.start_date_local.toLocalDate(), event.name, event.description, event.external_id)
    }

    override fun createCopyOnceNote(
        date: LocalDate,
        name: String,
        description: String,
        externalId: String,
    ): String {
        val response =
            intervalsApiClient.createEvent(
                calendarAccountId(),
                CreateEventRequestDTO("${date}T00:00:00", name, null, "NOTE", description, externalId),
            )
        return response?.id?.takeIf { it > 0 }?.toString()
            ?: throw PlatformException(Platform.INTERVALS, "Intervals.icu did not confirm the note ID")
    }

    override fun updateCopyOnceNote(
        id: String,
        date: LocalDate,
        description: String,
    ) {
        val response =
            intervalsApiClient.updateCopyOnceNote(
                calendarAccountId(),
                id,
                UpdateCopyOnceNoteRequestDTO("${date}T00:00:00", description),
            )
        if (response?.id?.toString() != id) {
            throw PlatformException(Platform.INTERVALS, "Intervals.icu did not confirm the note update")
        }
    }

    override fun createCopyOnceWorkout(
        sourcePlatform: Platform,
        workout: Workout,
    ): String {
        val key =
            SourceEventKey.from(sourcePlatform, workout.details.externalData)
                ?: throw PlatformException(sourcePlatform, "Cannot copy a workout without a valid source ID")
        if (sourcePlatform == Platform.TRAINING_PEAKS) {
            workout.details.externalData.trainingPeaksId
                ?.takeIf { (it.toLongOrNull() ?: 0) > 0 }
                ?: throw PlatformException(sourcePlatform, "Cannot copy a workout without a valid TrainingPeaks ID")
        }
        val response =
            intervalsApiClient.createEvent(
                calendarAccountId(),
                ToIntervalsWorkoutConverter().createEventRequestDTO(workout, key.toString()),
            )
        return response?.id?.takeIf { it > 0 }?.toString()
            ?: throw PlatformException(Platform.INTERVALS, "Intervals.icu did not confirm the event ID; review before retrying")
    }

    override fun appendCopyOnceMarker(
        workout: Workout,
        marker: CopyOnceMarker,
    ) {
        val id =
            workout.details.externalData.intervalsId
                ?: throw PlatformException(Platform.INTERVALS, "Cannot record a copy without an event ID")
        val date = workout.date ?: throw PlatformException(Platform.INTERVALS, "Cannot record a copy without an event date")

        fun current() =
            intervalsApiClient
                .getEventsForReconciliation(calendarAccountId(), date.toString(), date.toString())
                .singleOrNull { it.id.toString() == id }
                ?: throw PlatformException(Platform.INTERVALS, "The source event changed; review before retrying")
        val event = current()
        if (event.description != workout.details.description ||
            event.external_id != workout.intervalsExternalId ||
            event.start_date_local.toLocalDate() != date ||
            !event.isWorkout() ||
            event.paired_activity_id != null
        ) {
            throw PlatformException(Platform.INTERVALS, "The source event changed; review before retrying")
        }
        val description = listOfNotNull(event.description?.takeIf { it.isNotEmpty() }, marker.toString()).joinToString("\n")
        val response = intervalsApiClient.updateEventDescription(calendarAccountId(), id, UpdateEventDescriptionRequestDTO(description))
        if (response?.id?.toString() != id || current().description != description) {
            throw PlatformException(Platform.INTERVALS, "Could not verify the source copy record; review before retrying")
        }
    }

    override fun saveWorkoutsToCalendar(workouts: List<Workout>) {
        val converter = ToIntervalsWorkoutConverter()
        val requests = workouts.map { converter.createEventRequestDTO(it) }
        requests.forEach { request ->
            intervalsApiClient.createEvent(intervalsConfigurationRepository.getConfiguration().athleteId, request)
        }
    }

    override fun saveTrainerRoadWorkoutsToCalendar(workouts: List<Workout>) {
        if (workouts.any {
                (
                    it.details.externalData.trainerRoadId
                        ?.toLongOrNull() ?: 0
                ) <= 0 ||
                    it.date == null
            }
        ) {
            throw PlatformException(Platform.TRAINER_ROAD, "Cannot save a workout without a valid TrainerRoad ID and date")
        }
        val athleteId = intervalsConfigurationRepository.getConfiguration().athleteId
        val converter = ToIntervalsWorkoutConverter()
        val requests =
            workouts.map {
                val data = it.details.externalData
                val key = SourceEventKey.from(Platform.TRAINER_ROAD, data)
                if (data.trainerRoadActivityId != null && key == null) {
                    throw PlatformException(Platform.TRAINER_ROAD, "Cannot save a workout with an invalid activity ID")
                }
                converter.createEventRequestDTO(it, key?.toString())
            }
        requests.forEach { request ->
            val response = intervalsApiClient.createEvent(athleteId, request)
            if (response == null || response.id <= 0) {
                throw PlatformException(
                    Platform.INTERVALS,
                    "Intervals.icu did not confirm the event ID; check the calendar before retrying",
                )
            }
        }
    }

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
        val athleteId = intervalsConfigurationRepository.getConfiguration().athleteId
        val converter = ToIntervalsWorkoutConverter()
        val requests =
            workouts.map {
                val key =
                    SourceEventKey.from(sourcePlatform, it.details.externalData)
                        ?: throw PlatformException(sourcePlatform, "Cannot save a workout without a valid source event ID")
                converter.createEventRequestDTO(it, key.toString())
            }
        requests.forEach { request ->
            val response = intervalsApiClient.createEvent(athleteId, request)
            if (response == null || response.id <= 0) {
                throw PlatformException(
                    Platform.INTERVALS,
                    "Intervals.icu did not confirm the event ID; check the calendar before retrying",
                )
            }
        }
    }

    override fun validateSyncedWorkouts(
        sourcePlatform: Platform,
        workouts: List<Workout>,
    ) {
        val converter = ToIntervalsWorkoutConverter()
        workouts.forEach {
            val data = it.details.externalData
            if ((
                    sourcePlatform == Platform.TRAINING_PEAKS ||
                        (sourcePlatform == Platform.TRAINER_ROAD && data.trainerRoadActivityId != null)
                ) &&
                SourceEventKey.from(sourcePlatform, data) == null
            ) {
                throw PlatformException(sourcePlatform, "Cannot sync a workout with an invalid source event ID")
            }
            converter.createEventRequestDTO(it)
        }
    }

    override fun validateSyncedUpdates(
        sourcePlatform: Platform,
        updates: List<Pair<Workout, Workout>>,
    ) {
        updates.forEach { (source, target) -> validateSyncedUpdate(source, target, sourcePlatform) }
    }

    override fun hasExplicitTrainerRoadId(workout: Workout): Boolean = hasExplicitSyncId(workout, Platform.TRAINER_ROAD)

    override fun hasExplicitSyncId(
        workout: Workout,
        sourcePlatform: Platform,
    ): Boolean {
        if (workout.protectedFromTrainerRoadSync || ExternalData.hasAmbiguousMetadata(workout.details.description)) return false
        val data = workout.details.externalData
        val key = SourceEventKey.parse(workout.intervalsExternalId)
        if (sourcePlatform == Platform.TRAINING_PEAKS && key == null) {
            val rawKey = SourceEventKey.parseTrainingPeaksExternalId(workout.intervalsExternalId)
            if (rawKey != null) {
                return data.trainingPeaksId == rawKey.id && data.hasClearId(sourcePlatform, workout.details.description)
            }
        }
        return key?.platform == sourcePlatform ||
            if (sourcePlatform == Platform.TRAINER_ROAD) {
                data.hasClearTrainerRoadId(workout.details.description)
            } else {
                data.hasClearId(sourcePlatform, workout.details.description)
            }
    }

    override fun isTrainerRoadWorkoutUpToDate(
        source: Workout,
        target: Workout,
    ): Boolean = isSyncedWorkoutUpToDate(source, target, Platform.TRAINER_ROAD)

    override fun isSyncedWorkoutUpToDate(
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ): Boolean {
        val date = target.date
        val time = target.startTime
        if (date == null || time == null) {
            log.debug("Intervals.icu sync comparison differs: date or planned time")
            return false
        }
        val targetSourceId =
            target.details.externalData.idFor(sourcePlatform)
                ?: if (sourcePlatform == Platform.TRAINING_PEAKS) {
                    SourceEventKey.parseTrainingPeaksExternalId(target.intervalsExternalId)?.id
                } else {
                    null
                }
        if (source.date != date ||
            source.details.externalData.idFor(sourcePlatform) != targetSourceId ||
            !hasExplicitSyncId(target, sourcePlatform)
        ) {
            log.debug("Intervals.icu sync comparison differs: identity or date")
            return false
        }
        val workoutWithExternalIds = preserveExternalIds(source, target)
        val workout = if (source.startTime == null) workoutWithExternalIds.withStartTime(time) else workoutWithExternalIds
        val expected = ToIntervalsWorkoutConverter().createEventRequestDTO(workout)

        fun normalize(text: String): String {
            if (CopyOnceMarker.parseDescription(text) == null) {
                throw PlatformException(Platform.INTERVALS, "The event has an invalid copy record; review it before syncing")
            }
            val content = CopyOnceMarker.withoutMarkers(text).orEmpty()
            return content.replace("\r\n", "\n").replace("\r", "\n")
        }
        val metadata = workout.details.externalData.copy(intervalsId = null)
        val marker = metadata.toSimpleString()
        val actualDescription = normalize(target.details.description.orEmpty())
        val descriptionsMatch =
            normalize(expected.description) == actualDescription ||
                (
                    expected.description.endsWith(marker) &&
                        normalize(expected.description.removeSuffix(marker) + metadata.toLegacySimpleString()) == actualDescription
                )
        val difference =
            when {
                expected.name != target.details.name -> "title"
                expected.type != IntervalsTrainingTypeMapper.getByTrainingType(target.details.type) -> "workout type"
                java.time.LocalDateTime.parse(expected.start_date_local) != date.atTime(time) -> "planned time"
                sourcePlatform == Platform.TRAINER_ROAD_CALENDAR && expected.moving_time != target.details.duration?.seconds -> "duration"
                sourcePlatform == Platform.TRAINER_ROAD_CALENDAR &&
                    expected.icu_training_load != null &&
                    expected.icu_training_load != target.details.load -> "planned load"
                !descriptionsMatch -> "description"
                else -> null
            }
        if (difference != null) log.debug("Intervals.icu sync comparison differs: {}", difference)
        return difference == null
    }

    override fun deleteSyncedWorkout(workout: Workout) {
        deleteSyncedWorkout(workout, Platform.TRAINER_ROAD)
    }

    override fun deleteSyncedWorkout(
        workout: Workout,
        sourcePlatform: Platform,
    ) {
        if (!hasExplicitSyncId(workout, sourcePlatform)) {
            throw PlatformException(Platform.INTERVALS, "Cannot delete an event without a clear ${sourcePlatform.title} ID")
        }
        val eventId =
            workout.details.externalData.intervalsId
                ?.takeIf { it.isNotBlank() }
                ?: throw PlatformException(Platform.INTERVALS, "Cannot delete a workout without an Intervals.icu event ID")
        requireCurrentSyncedWorkout(workout, eventId, sourcePlatform)
        intervalsApiClient.deleteEvent(intervalsConfigurationRepository.getConfiguration().athleteId, eventId)
    }

    override fun updateSyncedWorkout(
        source: Workout,
        target: Workout,
    ) {
        updateSyncedWorkout(source, target, Platform.TRAINER_ROAD)
    }

    override fun updateSyncedWorkout(
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ) {
        val (eventId, request) = validateSyncedUpdate(source, target, sourcePlatform)
        val result =
            intervalsApiClient.updateEvent(
                intervalsConfigurationRepository.getConfiguration().athleteId,
                eventId,
                request,
            )
        if (result == null || result.id.toString() != eventId) {
            throw PlatformException(Platform.INTERVALS, "Intervals.icu did not confirm the event update for $eventId")
        }
    }

    private fun validateSyncedUpdate(
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ): Pair<String, CreateEventRequestDTO> {
        val sourceId = source.details.externalData.idFor(sourcePlatform)
        val sourceKey = SourceEventKey.from(sourcePlatform, source.details.externalData)
        val targetData = target.details.externalData
        val noteKeyIsClear =
            if (sourcePlatform == Platform.TRAINER_ROAD) {
                targetData.hasClearTrainerRoadActivityId(target.details.description)
            } else {
                targetData.hasClearId(sourcePlatform, target.details.description)
            }
        val keyMatches =
            sourceKey != null &&
                (
                    sourceKey == (
                        if (sourcePlatform == Platform.TRAINING_PEAKS) {
                            SourceEventKey.parseTrainingPeaksExternalId(target.intervalsExternalId)
                        } else {
                            SourceEventKey.parse(target.intervalsExternalId)
                        }
                    ) ||
                        (noteKeyIsClear && sourceKey == SourceEventKey.from(sourcePlatform, targetData))
                )
        val targetId = target.details.externalData.idFor(sourcePlatform)
        if (sourceId.isNullOrBlank() ||
            !hasExplicitSyncId(target, sourcePlatform) ||
            (targetId != null && sourceId != targetId) ||
            (!keyMatches && (sourceId != targetId || source.date != target.date)) ||
            source.date == null
        ) {
            throw PlatformException(Platform.INTERVALS, "Cannot update an event without a matching ${sourcePlatform.title} ID and date")
        }
        val eventId =
            target.details.externalData.intervalsId
                ?.takeIf { it.isNotBlank() }
                ?: throw PlatformException(Platform.INTERVALS, "Cannot update a workout without an Intervals.icu event ID")
        val current = requireCurrentSyncedWorkout(target, eventId, sourcePlatform)
        val sourceData = source.details.externalData
        val currentData = current.details.externalData
        if (sourceData.hasConflictingTrainerRoadId(currentData) ||
            (
                sourceData.trainingPeaksId != null &&
                    currentData.trainingPeaksId != null &&
                    sourceData.trainingPeaksId != currentData.trainingPeaksId
            ) ||
            (
                sourceData.trainerRoadActivityId != null &&
                    currentData.trainerRoadActivityId != null &&
                    sourceData.trainerRoadActivityId != currentData.trainerRoadActivityId
            ) ||
            (
                sourceData.trainerRoadCalendarId != null &&
                    currentData.trainerRoadCalendarId != null &&
                    sourceData.trainerRoadCalendarId != currentData.trainerRoadCalendarId
            )
        ) {
            throw PlatformException(Platform.INTERVALS, "Conflicting source IDs; review both workouts before syncing")
        }
        if (source.structure == null) {
            requireNoExistingStructure(current, eventId, sourcePlatform)
        }
        val sourceWithLoad =
            if (sourcePlatform == Platform.TRAINER_ROAD_CALENDAR && source.details.load == null) {
                source.copy(details = source.details.copy(load = current.details.load))
            } else {
                source
            }
        val workoutWithExternalIds = preserveExternalIds(sourceWithLoad, current)
        val workout = if (source.startTime == null) workoutWithExternalIds.withStartTime(current.startTime) else workoutWithExternalIds
        val request = ToIntervalsWorkoutConverter().createEventRequestDTO(workout, target.intervalsExternalId)
        request.description = CopyOnceMarker.preserveMarkers(request.description, current.details.description)
            ?: throw PlatformException(Platform.INTERVALS, "The event has an invalid copy record; review it before syncing")
        return eventId to request
    }

    private fun preserveExternalIds(
        source: Workout,
        target: Workout,
    ): Workout {
        val sourceData = source.details.externalData
        val targetData = target.details.externalData
        val externalData =
            sourceData.copy(
                trainingPeaksId = sourceData.trainingPeaksId ?: targetData.trainingPeaksId,
                trainerRoadId = sourceData.trainerRoadId ?: targetData.trainerRoadId,
                trainerRoadActivityId = sourceData.trainerRoadActivityId ?: targetData.trainerRoadActivityId,
                trainerRoadCalendarId = sourceData.trainerRoadCalendarId ?: targetData.trainerRoadCalendarId,
            )
        return source.copy(details = source.details.copy(externalData = externalData))
    }

    private fun requireCurrentSyncedWorkout(
        target: Workout,
        eventId: String,
        sourcePlatform: Platform,
    ): Workout {
        val date = target.date ?: throw PlatformException(Platform.INTERVALS, "Cannot modify an event without a date")
        val current =
            getWorkoutsForReconciliation(date, date)
                .singleOrNull { it.details.externalData.intervalsId == eventId }
        if (current == null ||
            current.date != date ||
            !hasExplicitSyncId(current, sourcePlatform) ||
            current.intervalsExternalId != target.intervalsExternalId ||
            current.details.externalData.trainerRoadActivityId != target.details.externalData.trainerRoadActivityId ||
            current.details.externalData.idFor(sourcePlatform) != target.details.externalData.idFor(sourcePlatform)
        ) {
            throw PlatformException(Platform.INTERVALS, "The event changed or became paired; preview again before syncing")
        }
        return current
    }

    private fun requireNoExistingStructure(
        target: Workout,
        eventId: String,
        sourcePlatform: Platform,
    ) {
        val date = requireNotNull(target.date)
        val event =
            getResolvedCalendarEvents(date, date).singleOrNull { it.id.toString() == eventId && it.isWorkout() }
                ?: throw PlatformException(Platform.INTERVALS, "The event changed; preview again before syncing")
        val (data, conflict) = intervalsExternalIdentity(event.id, event.description, event.external_id)
        val current =
            Workout(
                WorkoutDetails(event.mapType(), event.name, event.description, null, null, data),
                event.start_date_local.toLocalDate(),
                null,
                event.start_date_local.toLocalTime(),
                protectedFromTrainerRoadSync = event.paired_activity_id != null || conflict,
                intervalsExternalId = event.external_id,
            )
        if (event.start_date_local.toLocalDate() != date ||
            event.paired_activity_id != null ||
            data.idFor(sourcePlatform) != target.details.externalData.idFor(sourcePlatform) ||
            current.intervalsExternalId != target.intervalsExternalId ||
            !hasExplicitSyncId(current, sourcePlatform)
        ) {
            throw PlatformException(Platform.INTERVALS, "The event changed or became paired; preview again before syncing")
        }
        if (event.workout_doc?.steps?.isNotEmpty() == true) {
            throw PlatformException(
                Platform.INTERVALS,
                "The source workout has no convertible structure; existing Intervals.icu steps were preserved",
            )
        }
    }

    override fun saveWorkoutsToLibrary(
        libraryContainer: LibraryContainer,
        workouts: List<Workout>,
    ) {
        val toIntervalsWorkoutConverter = ToIntervalsWorkoutConverter()
        val requests = workouts.map { toIntervalsWorkoutConverter.createWorkoutRequestDTO(libraryContainer, it) }
        for (fromIndex in requests.indices step maxWorkoutsToSave) {
            val toIndex =
                if (fromIndex + maxWorkoutsToSave >= requests.size) requests.size else fromIndex + maxWorkoutsToSave
            intervalsApiClient.createWorkouts(
                intervalsConfigurationRepository.getConfiguration().athleteId,
                requests.subList(fromIndex, toIndex),
            )
        }
    }

    override fun getWorkoutsFromCalendar(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout> = getCalendarWorkouts(startDate, endDate)

    override fun getWorkoutsForReconciliationSource(
        startDate: LocalDate,
        endDate: LocalDate,
        types: List<TrainingType>,
    ): List<Workout> =
        getResolvedCalendarEvents(startDate, endDate).filter { it.isWorkout() }.map { event ->
            if (event.mapType() !in types) {
                val (data, conflict) = intervalsExternalIdentity(event.id, event.description, event.external_id)
                return@map Workout(
                    WorkoutDetails(event.mapType(), event.name, event.description, null, null, data),
                    event.start_date_local.toLocalDate(),
                    null,
                    event.start_date_local.toLocalTime(),
                    protectedFromTrainerRoadSync = event.paired_activity_id != null || conflict,
                    intervalsExternalId = event.external_id,
                )
            }
            val workout =
                try {
                    FromIntervalsWorkoutConverter(event).toWorkout()
                } catch (e: PlatformException) {
                    throw PlatformException(
                        Platform.INTERVALS,
                        "Cannot convert Intervals.icu event ${event.id}; no workouts were changed: ${e.message}",
                    )
                }
            workout
        }

    override fun getWorkoutsForReconciliation(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout> {
        val configuration = intervalsConfigurationRepository.getConfiguration()
        return intervalsApiClient
            .getEventsForReconciliation(configuration.athleteId, startDate.toString(), endDate.toString())
            .filter { it.isWorkout() }
            .map { event ->
                val (externalData, conflict) = intervalsExternalIdentity(event.id, event.description, event.external_id)
                Workout(
                    WorkoutDetails(
                        event.mapType(),
                        event.name,
                        event.description,
                        event.mapDuration(),
                        event.icu_training_load,
                        externalData,
                    ),
                    event.start_date_local.toLocalDate(),
                    null,
                    event.start_date_local.toLocalTime(),
                    protectedFromTrainerRoadSync = event.paired_activity_id != null || conflict,
                    intervalsExternalId = event.external_id,
                )
            }
    }

    @CatchFeignException(platform = Platform.INTERVALS)
    override fun getCopyOnceDestinationEvents(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<CopyOnceDestinationEvent> =
        intervalsApiClient
            .getEventsForCopyOnceDuplicateCheck(
                calendarAccountId(),
                startDate.toString(),
                endDate.toString(),
            ).asSequence()
            .filter { it.isWorkout() }
            .map {
                CopyOnceDestinationEvent(
                    it.id.toString(),
                    it.name,
                    it.start_date_local.toLocalDate(),
                    it.external_id,
                    it.description,
                )
            }.toList()

    override fun getOtherWorkoutsForReconciliation(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout> =
        getWorkoutsForReconciliation(LocalDate.of(1, 1, 1), LocalDate.of(9999, 12, 31))
            .filter { it.date != null && it.date !in startDate..endDate }

    private fun getCalendarWorkouts(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout> =
        getResolvedCalendarEvents(startDate, endDate)
            .filter {
                it.isWorkout()
            }.mapNotNull { toWorkout(it) }

    private fun getResolvedCalendarEvents(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<IntervalsEventDTO> {
        val configuration = intervalsConfigurationRepository.getConfiguration()
        return intervalsApiClient.getEvents(
            configuration.athleteId,
            startDate.toString(),
            endDate.toString(),
            configuration.powerRange,
            configuration.hrRange,
            configuration.paceRange,
        )
    }

    override fun getWorkoutFromLibrary(externalData: ExternalData): Workout {
        TODO("Not yet implemented")
    }

    override fun findWorkoutsFromLibraryByName(name: String): List<WorkoutDetails> {
        TODO("Not yet implemented")
    }

    override fun getWorkoutsFromLibrary(libraryContainer: LibraryContainer): List<Workout> {
        TODO("Not yet implemented")
    }

    override fun deleteWorkoutsFromCalendar(
        startDate: LocalDate,
        endDate: LocalDate,
    ) {
        TODO("Not yet implemented")
    }

    private fun toWorkout(eventDTO: IntervalsEventDTO): Workout? {
        return try {
            FromIntervalsWorkoutConverter(eventDTO).toWorkout()
        } catch (e: PlatformException) {
            log.warn("Could not convert an Intervals.icu workout; skipping ({})", e.javaClass.simpleName)
            return null
        }
    }
}
