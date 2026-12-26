package org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout

import config.TestUtils
import config.captureLogs
import config.mock.IntervalsApiClientMock
import config.mock.ObjectMapperFactory
import org.freekode.tp2intervals.app.workout.CopyFromCalendarToCalendarRequest
import org.freekode.tp2intervals.app.workout.SkippedSyncReason
import org.freekode.tp2intervals.app.workout.TrainerRoadSyncMode
import org.freekode.tp2intervals.app.workout.WorkoutService
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.domain.workout.structure.SingleStep
import org.freekode.tp2intervals.domain.workout.structure.StepLength
import org.freekode.tp2intervals.domain.workout.structure.StepTarget
import org.freekode.tp2intervals.domain.workout.structure.WorkoutStructure
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.IntervalsApiClient
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfiguration
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.TPToWorkoutConverter
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.TPWorkoutCalendarResponseDTO
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.util.ResourceUtils
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class IntervalsWorkoutRepositoryTest {
    private val objectMapper = ObjectMapperFactory.objectMapper()

    private val intervalsApiClient: IntervalsApiClient =
        IntervalsApiClientMock(
            objectMapper,
            ResourceUtils.getFile("classpath:intervals-events-response.json").inputStream(),
        )

    private val intervalsConfigurationRepository: IntervalsConfigurationRepository =
        getIntervalsConfigurationRepository()
    private val intervalsWorkoutRepository =
        IntervalsWorkoutRepository(intervalsApiClient, intervalsConfigurationRepository)

    @Test
    fun `calendar feed event sends planned duration load and distinct source identity`() {
        var saved: CreateEventRequestDTO? = null
        val client =
            mock(IntervalsApiClient::class.java) { call ->
                if (call.method.name == "createEvent") {
                    saved = call.getArgument(1)
                    EventWriteResponseDTO(1)
                } else {
                    org.mockito.Answers.RETURNS_DEFAULTS
                        .answer(call)
                }
            }
        val repository = IntervalsWorkoutRepository(client, intervalsConfigurationRepository)
        val day = LocalDate.now()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Ride (from calendar)",
                    "TSS 65, IF 0.72",
                    Duration.ofMinutes(75),
                    65,
                    ExternalData.empty().withTrainerRoadCalendar("calendar-id"),
                ),
                day,
                null,
                LocalTime.of(19, 0),
            )

        repository.saveSyncedWorkouts(Platform.TRAINER_ROAD_CALENDAR, listOf(source))

        val event = requireNotNull(saved)
        assertEquals(4500L, event.moving_time)
        assertEquals(65, event.icu_training_load)
        assertEquals("tp2i:v1:trcal:calendar-id", event.external_id)
        val json = objectMapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(event)
        assertEquals(4500L, json["moving_time"].asLong())
        assertEquals(65, json["icu_training_load"].asInt())
        val (data, conflict) = intervalsExternalIdentity(1, event.description, event.external_id)
        assertFalse(conflict)
        val target =
            Workout(
                source.details.copy(externalData = data, description = event.description),
                day,
                null,
                LocalTime.of(19, 0),
                intervalsExternalId = event.external_id,
            )
        assertTrue(repository.isSyncedWorkoutUpToDate(source, target, Platform.TRAINER_ROAD_CALENDAR))
        assertFalse(repository.hasExplicitTrainerRoadId(target))
    }

    @Test
    fun `calendar mirror retains target load and copy record when source has no load`() {
        val day = LocalDate.of(2026, 11, 23)
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Ride",
                    "Notes",
                    Duration.ofMinutes(60),
                    null,
                    ExternalData.empty().withTrainerRoadCalendar("calendar-id"),
                ),
                day,
                null,
                LocalTime.of(18, 30),
            )
        val marker = CopyOnceMarker(Platform.INTERVALS, "42", Platform.TRAINING_PEAKS, "athlete", "10").toString()
        val request = ToIntervalsWorkoutConverter().createEventRequestDTO(source, "tp2i:v1:trcal:calendar-id")
        val event =
            IntervalsEventIdentityDTO(
                42,
                "Ride",
                "${request.description}\n$marker",
                day.atTime(18, 30),
                "WORKOUT",
                "Ride",
                moving_time = 3600,
                icu_training_load = 65,
                external_id = request.external_id,
            )
        val api = RecordingClient(events = listOf(event))
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val target = repository.getWorkoutsForReconciliation(day, day).single()

        assertTrue(repository.isSyncedWorkoutUpToDate(source, target, Platform.TRAINER_ROAD_CALENDAR))
        val changed = source.copy(details = source.details.copy(name = "Changed"))
        repository.updateSyncedWorkout(changed, target, Platform.TRAINER_ROAD_CALENDAR)
        val updated = api.updatedRequests.single().second
        assertEquals(65, updated.icu_training_load)
        assertTrue(updated.description.contains(marker))
        val saved =
            IntervalsEventIdentityDTO(
                42,
                "Changed",
                updated.description,
                day.atTime(18, 30),
                "WORKOUT",
                "Ride",
                moving_time = 3600,
                icu_training_load = 65,
                external_id = request.external_id,
            )
        val savedRepository = IntervalsWorkoutRepository(RecordingClient(events = listOf(saved)), intervalsConfigurationRepository)
        assertTrue(
            savedRepository.isSyncedWorkoutUpToDate(
                changed,
                savedRepository.getWorkoutsForReconciliation(day, day).single(),
                Platform.TRAINER_ROAD_CALENDAR,
            ),
        )
    }

    @Test
    fun `calendar mirror refuses malformed Intervals copy records`() {
        val day = LocalDate.of(2026, 11, 23)
        val event =
            IntervalsEventIdentityDTO(
                42,
                "Ride",
                "//////////\ntrainerRoadCalendarId=calendar-id\ntp2i-copy-once:invalid",
                day.atTime(18, 30),
                "WORKOUT",
                "Ride",
                external_id = "tp2i:v1:trcal:calendar-id",
            )
        val api = RecordingClient(events = listOf(event))
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val target = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Changed",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoadCalendar("calendar-id"),
                ),
                day,
                null,
            )

        assertThrows(PlatformException::class.java) {
            repository.updateSyncedWorkout(source, target, Platform.TRAINER_ROAD_CALENDAR)
        }
        assertTrue(api.updatedRequests.isEmpty())
    }

    @Test
    fun `non-calendar events omit the new planned duration and load fields`() {
        val source =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Ride", null, Duration.ofMinutes(75), 65, ExternalData.empty()),
                LocalDate.now(),
                null,
            )
        val request = ToIntervalsWorkoutConverter().createEventRequestDTO(source)
        val json = objectMapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(request)
        assertFalse(json.has("moving_time"))
        assertFalse(json.has("icu_training_load"))
    }

    @Test
    fun `should parse hr workout`() {
        // when
        val workouts = intervalsWorkoutRepository.getWorkoutsFromCalendar(LocalDate.now(), LocalDate.now())

        // then
        assertTrue(workouts.isNotEmpty())

        val workout = findWorkoutWithName("hr test", workouts)
        val structure = workout.structure!!

        assertEquals(TrainingType.BIKE, workout.details.type)
        assertEquals(WorkoutStructure.TargetUnit.LTHR_PERCENTAGE, structure.target)
        assertEquals(5, structure.steps.size)
        // 10m 50-70% LTHR
        assertEquals(600.toLong(), (structure.steps[0] as SingleStep).length.value)
        assertEquals(50, (structure.steps[0] as SingleStep).target.start)
        assertEquals(70, (structure.steps[0] as SingleStep).target.end)
        // 10m 80% LTHR
        assertEquals(78, (structure.steps[1] as SingleStep).target.start)
        assertEquals(82, (structure.steps[1] as SingleStep).target.end)
        // 10m ramp 45-60% LTHR
        assertEquals(45, (structure.steps[2] as SingleStep).target.start)
        assertEquals(60, (structure.steps[2] as SingleStep).target.end)
        (structure.steps[2] as SingleStep).ramp
        // 10m Z2 HR
        assertEquals(68, (structure.steps[3] as SingleStep).target.start)
        assertEquals(82, (structure.steps[3] as SingleStep).target.end)
        // 10m Z3-Z4 HR
        assertEquals(83, (structure.steps[4] as SingleStep).target.start)
        assertEquals(105, (structure.steps[4] as SingleStep).target.end)
    }

    @Test
    fun `should parse power workout`() {
        // when
        val workouts = intervalsWorkoutRepository.getWorkoutsFromCalendar(LocalDate.now(), LocalDate.now())

        // then
        assertTrue(workouts.isNotEmpty())

        val workout = findWorkoutWithName("power test", workouts)
        val structure = workout.structure!!

        assertEquals(TrainingType.BIKE, workout.details.type)
        assertEquals(WorkoutStructure.TargetUnit.FTP_PERCENTAGE, structure.target)
        assertEquals(5, structure.steps.size)
        // 10m 10-30%
        assertEquals(600.toLong(), (structure.steps[0] as SingleStep).length.value)
        assertEquals(10, (structure.steps[0] as SingleStep).target.start)
        assertEquals(30, (structure.steps[0] as SingleStep).target.end)
        // 10m 40% 30-90rpm
        assertEquals(39, (structure.steps[1] as SingleStep).target.start)
        assertEquals(41, (structure.steps[1] as SingleStep).target.end)
        assertEquals(30, (structure.steps[1] as SingleStep).cadence!!.start)
        assertEquals(90, (structure.steps[1] as SingleStep).cadence!!.end)
        // 10m ramp 10-60%
        assertEquals(10, (structure.steps[2] as SingleStep).target.start)
        assertEquals(60, (structure.steps[2] as SingleStep).target.end)
        (structure.steps[2] as SingleStep).ramp
        // 10m Z2 85rpm
        assertEquals(56, (structure.steps[3] as SingleStep).target.start)
        assertEquals(75, (structure.steps[3] as SingleStep).target.end)
        assertEquals(85, (structure.steps[3] as SingleStep).cadence!!.start)
        assertEquals(85, (structure.steps[3] as SingleStep).cadence!!.end)
        // 10m Z3-Z4
        assertEquals(76, (structure.steps[4] as SingleStep).target.start)
        assertEquals(105, (structure.steps[4] as SingleStep).target.end)
    }

    @Test
    fun `preserves a TrainerRoad single power target instead of the resolved tolerance`() {
        fun convert(description: String): SingleStep {
            val event =
                objectMapper.readValue(
                    """{"id":42,"name":"Workout","description":${objectMapper.writeValueAsString(description)},
                    "start_date_local":"2026-11-28T00:00:00","category":"WORKOUT","type":"Ride",
                    "workout_doc":{"ftp":250,"target":"POWER","steps":[{
                      "text":"Work","duration":60,"power":{"value":94,"units":"%ftp"},
                      "_power":{"value":235,"start":230,"end":240}
                    }]}}""",
                    IntervalsEventDTO::class.java,
                )
            return FromIntervalsWorkoutConverter(event)
                .toWorkout()
                .structure!!
                .steps
                .single() as SingleStep
        }

        val trainerRoad = convert("Workout\n//////////\ntrainerRoadId=123")
        assertEquals(94, trainerRoad.target.start)
        assertEquals(94, trainerRoad.target.end)

        val ordinaryIntervals = convert("Workout")
        assertEquals(92, ordinaryIntervals.target.start)
        assertEquals(96, ordinaryIntervals.target.end)
    }

    @Test
    fun `should parse pace workout`() {
        // when
        val workouts = intervalsWorkoutRepository.getWorkoutsFromCalendar(LocalDate.now(), LocalDate.now())

        // then
        assertTrue(workouts.isNotEmpty())

        val workout = findWorkoutWithName("pace test", workouts)
        val structure = workout.structure!!

        assertEquals(TrainingType.RUN, workout.details.type)
        assertEquals(WorkoutStructure.TargetUnit.PACE_PERCENTAGE, structure.target)
        assertEquals(4, structure.steps.size)
        // 10m 70% Pace
        assertEquals(600.toLong(), (structure.steps[0] as SingleStep).length.value)
        assertEquals(68, (structure.steps[0] as SingleStep).target.start)
        assertEquals(72, (structure.steps[0] as SingleStep).target.end)
        // 10m 80-110% Pace
        assertEquals(80, (structure.steps[1] as SingleStep).target.start)
        assertEquals(110, (structure.steps[1] as SingleStep).target.end)
        // 10m Z2 Pace
        assertEquals(79, (structure.steps[2] as SingleStep).target.start)
        assertEquals(88, (structure.steps[2] as SingleStep).target.end)
        // 10m Z3-Z5 Pace
        assertEquals(89, (structure.steps[3] as SingleStep).target.start)
        assertEquals(103, (structure.steps[3] as SingleStep).target.end)
    }

    @Test
    fun `should parse pace workout with distance based steps`() {
        // when
        val workouts = intervalsWorkoutRepository.getWorkoutsFromCalendar(LocalDate.now(), LocalDate.now())

        // then
        assertTrue(workouts.isNotEmpty())

        val workout = findWorkoutWithName("distance test", workouts)
        val structure = workout.structure!!

        assertEquals(TrainingType.SWIM, workout.details.type)
        assertEquals(WorkoutStructure.TargetUnit.PACE_PERCENTAGE, structure.target)
        assertEquals(4, structure.steps.size)

        TestUtils.assertStep(structure.steps[0], 800, StepLength.LengthUnit.METERS, 20, 20)
        TestUtils.assertStep(structure.steps[1], 500, StepLength.LengthUnit.METERS, 70, 70)
        TestUtils.assertStep(structure.steps[2], 600, StepLength.LengthUnit.SECONDS, 20, 20)
        TestUtils.assertStep(structure.steps[3], 300, StepLength.LengthUnit.METERS, 100, 100)
    }

    @Test
    fun `should parse virtual ride workout`() {
        // when
        val workouts = intervalsWorkoutRepository.getWorkoutsFromCalendar(LocalDate.now(), LocalDate.now())

        // then
        assertTrue(workouts.isNotEmpty())

        val workout = findWorkoutWithName("virtual ride test", workouts)
        assertEquals(TrainingType.VIRTUAL_BIKE, workout.details.type)
        assertEquals(WorkoutStructure.TargetUnit.FTP_PERCENTAGE, workout.structure!!.target)
        assertEquals(5, workout.structure!!.steps.size)
    }

    @Test
    fun `should parse other workout`() {
        // when
        val workouts = intervalsWorkoutRepository.getWorkoutsFromCalendar(LocalDate.now(), LocalDate.now())

        // then
        assertTrue(workouts.isNotEmpty())

        val workout = findWorkoutWithName("other test", workouts)
        assertEquals(TrainingType.UNKNOWN, workout.details.type)
        assertEquals(Duration.ofMinutes(45), workout.details.duration)
        assertEquals(32, workout.details.load)
        assertEquals(null, workout.structure)
    }

    @Test
    fun `deletes only an identified TrainerRoad event`() {
        val api = RecordingClient()
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("Original")
        val target = source.copy(details = source.details.copy(externalData = source.details.externalData.withIntervals("42")))

        repository.deleteSyncedWorkout(target)

        assertEquals("42", api.deletedEventIds.single())
    }

    @Test
    fun `protects paired Intervals events from source calendar reconciliation`() {
        val day = LocalDate.of(2026, 11, 23)
        val event =
            objectMapper.readValue(
                """{"id":42,"name":"Workout","description":"//////////\ntrainingPeaksId=tp-1","start_date_local":"2026-11-23T18:30:00","category":"WORKOUT","type":"Ride","paired_activity_id":7}""",
                IntervalsEventIdentityDTO::class.java,
            )
        val api = RecordingClient(events = listOf(event))
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val target = repository.getWorkoutsForReconciliation(day, day).single()

        assertTrue(target.protectedFromTrainerRoadSync)
        assertFalse(repository.hasExplicitSyncId(target, Platform.TRAINING_PEAKS))
        assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
            repository.deleteSyncedWorkout(target, Platform.TRAINING_PEAKS)
        }
        assertTrue(api.deletedEventIds.isEmpty())
    }

    @Test
    fun `resolved reconciliation source retains structure identity and paired protection`() {
        val date = LocalDate.of(2026, 11, 23)
        val fixture =
            objectMapper
                .readTree(ResourceUtils.getFile("classpath:intervals-events-response.json"))
                .first { it.path("name").asText() == "hr test" }
                .deepCopy<com.fasterxml.jackson.databind.node.ObjectNode>()
        fixture.put("paired_activity_id", 7)
        val event = objectMapper.treeToValue(fixture, IntervalsEventDTO::class.java)
        val api = mock(IntervalsApiClient::class.java)
        `when`(api.getEvents("athleteId", date.toString(), date.toString(), 0.1f, 0.2f, 0.3f))
            .thenReturn(listOf(event))
        val workout =
            IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
                .getWorkoutsForReconciliationSource(date, date, listOf(TrainingType.BIKE))
                .single()

        assertEquals(5, requireNotNull(workout.structure).steps.size)
        assertEquals(event.id.toString(), workout.details.externalData.intervalsId)
        assertEquals(event.start_date_local.toLocalTime(), workout.startTime)
        assertTrue(workout.protectedFromTrainerRoadSync)
    }

    @Test
    fun `unconvertible source event aborts reconciliation instead of appearing stale`() {
        val date = LocalDate.of(2026, 11, 23)
        val fixture =
            objectMapper
                .readTree(ResourceUtils.getFile("classpath:intervals-events-response.json"))
                .first { it.path("name").asText() == "hr test" }
                .deepCopy<com.fasterxml.jackson.databind.node.ObjectNode>()
        (fixture.get("workout_doc") as com.fasterxml.jackson.databind.node.ObjectNode).put("target", "UNSUPPORTED")
        val event = objectMapper.treeToValue(fixture, IntervalsEventDTO::class.java)
        val api = mock(IntervalsApiClient::class.java)
        `when`(api.getEvents("athleteId", date.toString(), date.toString(), 0.1f, 0.2f, 0.3f))
            .thenReturn(listOf(event))

        assertThrows(PlatformException::class.java) {
            IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
                .getWorkoutsForReconciliationSource(date, date, listOf(TrainingType.BIKE))
        }
    }

    @Test
    fun `mirror retains an unsupported unselected source identity while syncing selected workouts`() {
        val date = LocalDate.of(2026, 11, 23)
        val fixture =
            objectMapper
                .readTree(ResourceUtils.getFile("classpath:intervals-events-response.json"))
                .first { it.path("name").asText() == "hr test" }
                .deepCopy<com.fasterxml.jackson.databind.node.ObjectNode>()
        fixture.put("id", 42).put("type", "Run").put("start_date_local", "2026-11-23T18:00:00")
        (fixture.get("workout_doc") as com.fasterxml.jackson.databind.node.ObjectNode).put("target", "UNSUPPORTED")
        val unsupported = objectMapper.treeToValue(fixture, IntervalsEventDTO::class.java)
        val selected =
            objectMapper.readValue(
                """{"id":43,"name":"Bike","start_date_local":"2026-11-23T18:00:00","category":"WORKOUT","type":"Ride"}""",
                IntervalsEventDTO::class.java,
            )
        val source =
            IntervalsWorkoutRepository(RecordingClient(resolvedEvents = listOf(unsupported, selected)), intervalsConfigurationRepository)
        val target = mock(WorkoutRepository::class.java)
        `when`(target.platform()).thenReturn(Platform.TRAINING_PEAKS)
        val existing =
            Workout(
                WorkoutDetails(
                    TrainingType.RUN,
                    "Run",
                    "//////////\nintervalsId=42",
                    null,
                    null,
                    ExternalData.empty().withIntervals("42").withTrainingPeaks("tp-42"),
                ),
                date,
                null,
            )
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        `when`(target.hasExplicitSyncId(existing, Platform.INTERVALS)).thenReturn(true)
        val service = WorkoutService(listOf(source, target), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                date,
                date,
                listOf(TrainingType.BIKE),
                true,
                Platform.INTERVALS,
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )

        val preview = service.previewTrainerRoadSync(request)
        assertEquals(1, preview.copied)
        assertEquals(1, preview.filteredOut)
        assertEquals(0, preview.removed)
        assertEquals(preview, service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions)))
        verify(target, never()).deleteSyncedWorkout(existing, Platform.INTERVALS)
    }

    @Test
    fun `TrainingPeaks mirror skips conflicting TrainerRoad identities and preserves compatible identities`() {
        val day = LocalDate.of(2026, 11, 23)
        for ((sourceId, targetId) in listOf("123" to "999", "123" to "123", null to "123", "123" to null)) {
            val marker = "//////////\ntrainingPeaksId=456" + (targetId?.let { "\ntrainerRoadId=$it" } ?: "")
            val event = IntervalsEventIdentityDTO(42, "Old", marker, day.atTime(18, 30), "WORKOUT", "Ride")
            val api = RecordingClient(events = listOf(event))
            val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
            val data = ExternalData.empty().withTrainingPeaks("456").let { if (sourceId == null) it else it.withTrainerRoad(sourceId) }
            val workout = Workout(WorkoutDetails(TrainingType.BIKE, "Changed", "Notes", null, null, data), day, null)
            val source = mock(WorkoutRepository::class.java)
            `when`(source.platform()).thenReturn(Platform.TRAINING_PEAKS)
            `when`(source.getWorkoutsForReconciliation(day, day)).thenReturn(listOf(workout))
            val service = WorkoutService(listOf(source, repository), emptyList())
            val request =
                CopyFromCalendarToCalendarRequest(
                    day,
                    day,
                    listOf(TrainingType.BIKE),
                    true,
                    Platform.TRAINING_PEAKS,
                    Platform.INTERVALS,
                    trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                    allowStaleRemoval = true,
                )
            val preview = service.previewTrainerRoadSync(request)
            assertEquals(preview, service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions)))
            if (sourceId != null && targetId != null && sourceId != targetId) {
                assertEquals(SkippedSyncReason.CONFLICTING_TRAINERROAD_ID, preview.skippedWorkouts.single().reason)
                assertTrue(api.updatedRequests.isEmpty())
                assertTrue(api.deletedEventIds.isEmpty())
            } else {
                assertEquals(1, preview.updated)
                val updatedData =
                    ExternalData.empty().fromSimpleString(
                        api.updatedRequests
                            .single()
                            .second.description,
                    )
                assertEquals(sourceId ?: targetId, updatedData.trainerRoadId)
            }
        }
    }

    @Test
    fun `TrainingPeaks update rechecks TrainerRoad identity after planning`() {
        val day = LocalDate.of(2026, 11, 23)
        val old =
            IntervalsEventIdentityDTO(
                42,
                "Old",
                "//////////\ntrainingPeaksId=456\ntrainerRoadId=123",
                day.atTime(18, 30),
                "WORKOUT",
                "Ride",
            )
        val changed =
            IntervalsEventIdentityDTO(
                42,
                "Old",
                "//////////\ntrainingPeaksId=456\ntrainerRoadId=999",
                day.atTime(18, 30),
                "WORKOUT",
                "Ride",
            )
        val oldRepository = IntervalsWorkoutRepository(RecordingClient(events = listOf(old)), intervalsConfigurationRepository)
        val target = oldRepository.getWorkoutsForReconciliation(day, day).single()
        val api = RecordingClient(events = listOf(changed))
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Changed",
                    "Notes",
                    null,
                    null,
                    ExternalData.empty().withTrainingPeaks("456").withTrainerRoad("123"),
                ),
                day,
                null,
            )

        assertThrows(PlatformException::class.java) { repository.updateSyncedWorkout(source, target, Platform.TRAINING_PEAKS) }
        assertTrue(api.updatedRequests.isEmpty())
    }

    @Test
    fun `TrainingPeaks update refuses a conflicting calendar feed identity`() {
        val day = LocalDate.of(2026, 11, 23)
        val event =
            IntervalsEventIdentityDTO(
                42,
                "Old",
                "//////////\ntrainingPeaksId=456\ntrainerRoadCalendarId=other-calendar",
                day.atTime(18, 30),
                "WORKOUT",
                "Ride",
            )
        val api = RecordingClient(events = listOf(event))
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val target = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Changed",
                    "Notes",
                    null,
                    null,
                    ExternalData.empty().withTrainingPeaks("456").withTrainerRoadCalendar("source-calendar"),
                ),
                day,
                null,
            )

        assertThrows(PlatformException::class.java) {
            repository.updateSyncedWorkout(source, target, Platform.TRAINING_PEAKS)
        }
        assertTrue(api.updatedRequests.isEmpty())
    }

    @Test
    fun `refuses deletion without both IDs`() {
        val api = RecordingClient()
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("Workout")
        val missingTrainerRoadId = source.copy(details = source.details.copy(externalData = ExternalData.empty().withIntervals("42")))
        assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
            repository.deleteSyncedWorkout(missingTrainerRoadId)
        }
        assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
            repository.deleteSyncedWorkout(source)
        }
        assertTrue(api.deletedEventIds.isEmpty())
    }

    @Test
    fun `delete failure propagates`() {
        val api = RecordingClient(failDelete = true)
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("Workout")
        val target = source.copy(details = source.details.copy(externalData = source.details.externalData.withIntervals("42")))
        assertThrows(IllegalStateException::class.java) {
            repository.deleteSyncedWorkout(target)
        }
    }

    @Test
    fun `updates a matching event in place preserving time when no default is specified`() {
        val api = RecordingClient()
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("New")
        val target =
            source.copy(
                startTime = LocalTime.of(18, 30),
                details = source.details.copy(externalData = source.details.externalData.withIntervals("42")),
            )

        repository.updateSyncedWorkout(sourceForWrite(source), target)

        val (id, request) = api.updatedRequests.single()
        assertEquals("42", id)
        assertEquals("New", request.name)
        assertEquals("2026-11-23T18:30:00", request.start_date_local)
        assertTrue(api.deletedEventIds.isEmpty())
    }

    @Test
    fun `update preserves an existing midnight time when no default is specified`() {
        val api =
            RecordingClient(
                events =
                    listOf(
                        IntervalsEventIdentityDTO(
                            42,
                            "Workout",
                            "//////////\ntrainerRoadId=123",
                            LocalDateTime.of(2026, 11, 23, 0, 0),
                            "WORKOUT",
                            "Ride",
                        ),
                    ),
            )
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("Workout")
        val target =
            source.copy(
                startTime = LocalTime.MIDNIGHT,
                details = source.details.copy(externalData = source.details.externalData.withIntervals("42")),
            )

        repository.updateSyncedWorkout(sourceForWrite(source), target)
        repository.updateSyncedWorkout(sourceForWrite(source).withStartTime(LocalTime.MIDNIGHT), target)

        assertEquals("2026-11-23T00:00:00", api.updatedRequests[0].second.start_date_local)
        assertEquals("2026-11-23T00:00:00", api.updatedRequests[1].second.start_date_local)
    }

    @Test
    fun `comparison checks rendered workout content and preserves existing time by default`() {
        val repository = IntervalsWorkoutRepository(RecordingClient(), intervalsConfigurationRepository)
        val source =
            trainerRoadWorkout("Workout").copy(
                details = trainerRoadWorkout("Workout").details.copy(description = "Description"),
                structure =
                    WorkoutStructure(
                        WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
                        listOf(SingleStep("Warmup", StepLength.seconds(300), StepTarget(50, 50), null, false)),
                    ),
            )
        val time = LocalTime.of(18, 30)
        val rendered = ToIntervalsWorkoutConverter().createEventRequestDTO(source.withStartTime(time))
        val target =
            source.copy(
                details =
                    source.details.copy(
                        description = rendered.description.replace("\n", "\r\n"),
                        externalData = source.details.externalData.withIntervals("42"),
                    ),
                structure = null,
                startTime = time,
            )

        assertTrue(repository.isTrainerRoadWorkoutUpToDate(source, target))
        assertTrue(repository.isTrainerRoadWorkoutUpToDate(source.withStartTime(time), target))
        assertTrue(!repository.isTrainerRoadWorkoutUpToDate(source.withStartTime(LocalTime.NOON), target))
        val messages =
            captureLogs(IntervalsWorkoutRepository::class.java) {
                assertTrue(
                    !repository.isTrainerRoadWorkoutUpToDate(
                        source.copy(details = source.details.copy(name = "Private workout")),
                        target,
                    ),
                )
            }
        assertEquals(listOf("Intervals.icu sync comparison differs: title"), messages)
        assertTrue(!repository.isTrainerRoadWorkoutUpToDate(source.copy(details = source.details.copy(type = TrainingType.RUN)), target))
        assertTrue(!repository.isTrainerRoadWorkoutUpToDate(source.copy(details = source.details.copy(description = "Changed")), target))
        val changedStep =
            source.copy(
                structure =
                    WorkoutStructure(
                        WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
                        listOf(SingleStep("Warmup", StepLength.seconds(301), StepTarget(50, 50), null, false)),
                    ),
            )
        assertTrue(!repository.isTrainerRoadWorkoutUpToDate(changedStep, target))
    }

    @Test
    fun `mirror retains TrainingPeaks ID and protects an unverified stale event`() {
        val day = LocalDate.of(2026, 11, 23)
        val time = LocalTime.of(18, 30)
        val source = sourceForWrite(trainerRoadWorkout("Workout"))
        val sourceWithTrainingPeaks =
            source.copy(
                details = source.details.copy(externalData = source.details.externalData.withTrainingPeaks("456")),
            )
        val rendered = ToIntervalsWorkoutConverter().createEventRequestDTO(sourceWithTrainingPeaks.withStartTime(time))

        fun event(
            name: String,
            description: String,
        ) = objectMapper.readValue(
            """{"id":42,"name":${objectMapper.writeValueAsString(
                name,
            )},"description":${objectMapper.writeValueAsString(
                description,
            )},"start_date_local":"2026-11-23T18:30:00","category":"WORKOUT","type":"Ride"}""",
            IntervalsEventIdentityDTO::class.java,
        )
        val legacyDescription =
            rendered.description.replace(
                "//////////\ntrainingPeaksId=456\ntrainerRoadId=123",
                "                //////////\n                trainingPeaksId=456\ntrainerRoadId=123",
            )
        assertTrue(legacyDescription != rendered.description)
        val api = RecordingClient(events = listOf(event("Workout", legacyDescription)))
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val trainerRoad = mock(WorkoutRepository::class.java)
        `when`(trainerRoad.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(trainerRoad.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(listOf(source), emptyList()))
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )
        val service = WorkoutService(listOf(trainerRoad, repository), emptyList())
        assertEquals(0, service.copyWorkoutsC2C(request).updated)
        assertTrue(api.updatedRequests.isEmpty())
        val target = repository.getWorkoutsForReconciliation(day, day).single()
        assertFalse(
            repository.isTrainerRoadWorkoutUpToDate(
                source,
                target.copy(details = target.details.copy(description = legacyDescription.replace("Workout description", "Changed"))),
            ),
        )

        val changed = source.copy(details = source.details.copy(name = "Updated"))
        `when`(trainerRoad.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(listOf(changed), emptyList()))
        assertEquals(1, service.copyWorkoutsC2C(request).updated)
        val updated = api.updatedRequests.single().second
        val ids = ExternalData.empty().fromSimpleString(updated.description)
        assertEquals("456", ids.trainingPeaksId)
        assertEquals("123", ids.trainerRoadId)
        assertTrue(ids.hasClearTrainerRoadId(updated.description))

        val staleApi = RecordingClient(events = listOf(event(updated.name, updated.description)))
        val staleRepository = IntervalsWorkoutRepository(staleApi, intervalsConfigurationRepository)
        `when`(trainerRoad.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(emptyList(), emptyList()))
        val staleService = WorkoutService(listOf(trainerRoad, staleRepository), emptyList())
        val staleResult = staleService.copyWorkoutsC2C(request)
        assertEquals(0, staleResult.removed)
        assertEquals(1, staleResult.skipped)
        assertTrue(staleApi.deletedEventIds.isEmpty())

        val ambiguousApi =
            RecordingClient(
                events =
                    listOf(
                        event(
                            "Workout",
                            "//////////\ntrainerRoadId=123\ntrainingPeaksId=456\ntrainingPeaksId=789",
                        ),
                    ),
            )
        val ambiguousService =
            WorkoutService(
                listOf(trainerRoad, IntervalsWorkoutRepository(ambiguousApi, intervalsConfigurationRepository)),
                emptyList(),
            )
        val result = ambiguousService.copyWorkoutsC2C(request)
        assertEquals(0, result.removed)
        assertEquals(1, result.skipped)
        assertTrue(ambiguousApi.deletedEventIds.isEmpty())
    }

    @Test
    fun `mirror protects a stale workout copied from TrainingPeaks with both IDs`() {
        val day = LocalDate.of(2026, 11, 23)
        val trainingPeaksWorkout =
            TPToWorkoutConverter().toWorkout(
                TPWorkoutCalendarResponseDTO(
                    day.atStartOfDay(),
                    "456",
                    2,
                    "Workout",
                    null,
                    null,
                    "Description\n//////////\ntrainerRoadId=123",
                    null,
                    null,
                ),
            )
        val source = mock(WorkoutRepository::class.java)
        `when`(source.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(source.getWorkoutsFromCalendar(day, day)).thenReturn(listOf(trainingPeaksWorkout))
        val copyApi = RecordingClient()
        val copyService =
            WorkoutService(
                listOf(source, IntervalsWorkoutRepository(copyApi, intervalsConfigurationRepository)),
                emptyList(),
            )
        val copyRequest =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                false,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
            )
        assertEquals(1, copyService.copyWorkoutsC2C(copyRequest).copied)
        val copied = copyApi.createdRequests.single()
        val ids = ExternalData.empty().fromSimpleString(copied.description)
        assertEquals("456", ids.trainingPeaksId)
        assertEquals("123", ids.trainerRoadId)

        val event =
            objectMapper.readValue(
                """{"id":42,"name":${objectMapper.writeValueAsString(
                    copied.name,
                )},"description":${objectMapper.writeValueAsString(
                    copied.description,
                )},"start_date_local":${objectMapper.writeValueAsString(copied.start_date_local)},"category":"WORKOUT","type":"Ride"}""",
                IntervalsEventIdentityDTO::class.java,
            )
        val mirrorApi = RecordingClient(events = listOf(event))
        val trainerRoad = mock(WorkoutRepository::class.java)
        `when`(trainerRoad.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(trainerRoad.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(emptyList(), emptyList()))
        val mirrorService =
            WorkoutService(
                listOf(trainerRoad, IntervalsWorkoutRepository(mirrorApi, intervalsConfigurationRepository)),
                emptyList(),
            )
        val mirrorRequest =
            copyRequest.copy(
                sourcePlatform = Platform.TRAINER_ROAD,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )
        val result = mirrorService.copyWorkoutsC2C(mirrorRequest)
        assertEquals(0, result.removed)
        assertEquals(1, result.skipped)
        assertTrue(mirrorApi.deletedEventIds.isEmpty())
    }

    @Test
    fun `TrainingPeaks mirror recognizes legacy multi-ID formatting without hiding content changes`() {
        val day = LocalDate.of(2026, 11, 23)
        val source =
            TPToWorkoutConverter().toWorkout(
                TPWorkoutCalendarResponseDTO(
                    day.atStartOfDay(),
                    "456",
                    2,
                    "Workout",
                    null,
                    null,
                    "Description\n//////////\ntrainerRoadId=123",
                    null,
                    null,
                ),
            )
        val time = LocalTime.of(18, 30)
        val rendered = ToIntervalsWorkoutConverter().createEventRequestDTO(source.withStartTime(time))
        val legacy =
            rendered.description.replace(
                "//////////\ntrainingPeaksId=456\ntrainerRoadId=123",
                "                //////////\n                trainingPeaksId=456\ntrainerRoadId=123",
            )
        assertTrue(legacy != rendered.description)
        val target =
            source.copy(
                details =
                    source.details.copy(
                        description = legacy,
                        externalData = source.details.externalData.withIntervals("42"),
                    ),
                startTime = time,
            )
        val repository = IntervalsWorkoutRepository(RecordingClient(), intervalsConfigurationRepository)

        assertTrue(repository.isSyncedWorkoutUpToDate(source, target, Platform.TRAINING_PEAKS))
        assertFalse(
            repository.isSyncedWorkoutUpToDate(
                source.copy(details = source.details.copy(name = "Changed")),
                target,
                Platform.TRAINING_PEAKS,
            ),
        )
    }

    @Test
    fun `update requires matching IDs and a confirmed event response`() {
        val api = RecordingClient(confirmUpdate = false)
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("Workout")
        val target = source.copy(details = source.details.copy(externalData = source.details.externalData.withIntervals("42")))
        assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
            repository.updateSyncedWorkout(sourceForWrite(source).copy(date = source.date!!.plusDays(1)), target)
        }
        assertTrue(api.updatedRequests.isEmpty())
        assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
            repository.updateSyncedWorkout(sourceForWrite(source), target)
        }
        assertTrue(api.deletedEventIds.isEmpty())
    }

    @Test
    fun `operations require a single valid matching ID`() {
        val api = RecordingClient()
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("Workout")
        val target = source.copy(details = source.details.copy(externalData = source.details.externalData.withIntervals("42")))
        repository.updateSyncedWorkout(sourceForWrite(source), target)
        repository.deleteSyncedWorkout(target)
        assertEquals("42", api.updatedRequests.single().first)
        assertEquals(listOf("42"), api.deletedEventIds)

        for (description in listOf(
            "No metadata",
            "//////////\ntrainerRoadId=999",
            "//////////\ntrainerRoadId=123\ntrainerRoadId=999",
            "//////////\ntrainerRoadId=not-a-number",
            "//////////\ntrainerRoadId=123\ntrainingPeaksId=456\ntrainingPeaksId=789",
            "//////////\ntrainerRoadId=123\ntrainingPeaksId=",
        )) {
            val invalid = target.copy(details = target.details.copy(description = description))
            assertTrue(!repository.hasExplicitTrainerRoadId(invalid))
            assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
                repository.updateSyncedWorkout(sourceForWrite(source), invalid)
            }
            assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
                repository.deleteSyncedWorkout(invalid)
            }
        }
        assertEquals(1, api.updatedRequests.size)
        assertEquals(1, api.deletedEventIds.size)
    }

    @Test
    fun `rechecks TrainerRoad events that became paired before update or deletion`() {
        val api =
            RecordingClient(
                events =
                    listOf(
                        IntervalsEventIdentityDTO(
                            42,
                            "Workout",
                            "//////////\ntrainerRoadId=123",
                            LocalDateTime.of(2026, 11, 23, 18, 30),
                            "WORKOUT",
                            "Ride",
                            paired_activity_id = 7,
                        ),
                    ),
            )
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("Workout")
        val target = source.copy(details = source.details.copy(externalData = source.details.externalData.withIntervals("42")))

        assertThrows(PlatformException::class.java) { repository.updateSyncedWorkout(sourceForWrite(source), target) }
        assertThrows(PlatformException::class.java) { repository.deleteSyncedWorkout(target) }
        assertTrue(api.updatedRequests.isEmpty())
        assertTrue(api.deletedEventIds.isEmpty())
    }

    @Test
    fun `preserves existing Intervals steps when the source has no structure`() {
        val event =
            objectMapper.readValue(
                """{"id":42,"name":"Workout","description":"//////////\ntrainerRoadId=123",
               "start_date_local":"2026-11-23T18:30:00","category":"WORKOUT","type":"Ride",
               "workout_doc":{"target":"POWER","steps":[{"duration":60}]}}""",
                IntervalsEventDTO::class.java,
            )
        val identity =
            IntervalsEventIdentityDTO(
                42,
                "Workout",
                event.description,
                event.start_date_local,
                "WORKOUT",
                "Ride",
            )
        val api = RecordingClient(events = listOf(identity), resolvedEvents = listOf(event))
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = sourceForWrite(trainerRoadWorkout("Changed"))
        val date = requireNotNull(source.date)
        val target = repository.getWorkoutsForReconciliation(date, date).single()

        assertThrows(PlatformException::class.java) { repository.updateSyncedWorkout(source, target) }
        assertTrue(api.updatedRequests.isEmpty())
    }

    @Test
    fun `mirror can change a marked event regardless of origin but protects an unmarked event`() {
        fun event(
            id: Int,
            description: String,
        ) = objectMapper.readValue(
            """{"id":$id,"name":"Manually edited","description":${objectMapper.writeValueAsString(
                description,
            )},"start_date_local":"2026-11-23T18:00:00","category":"WORKOUT","type":"Ride"}""",
            IntervalsEventIdentityDTO::class.java,
        )
        val api =
            RecordingClient(
                events =
                    listOf(
                        event(42, "Manually edited\n//////////\ntrainerRoadId=123"),
                        event(43, "Manually created without a TrainerRoad ID"),
                    ),
            )
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = trainerRoadWorkout("Workout")
        val date = requireNotNull(source.date)
        val (marked, unmarked) = repository.getWorkoutsForReconciliation(date, date)

        repository.updateSyncedWorkout(sourceForWrite(source), marked)
        repository.deleteSyncedWorkout(marked)
        assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
            repository.updateSyncedWorkout(sourceForWrite(source), unmarked)
        }
        assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
            repository.deleteSyncedWorkout(unmarked)
        }
        assertEquals(listOf("42"), api.updatedRequests.map { it.first })
        assertEquals(listOf("42"), api.deletedEventIds)
    }

    @Test
    fun `missing create response fails`() {
        val api = RecordingClient(confirmCreate = false)
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        assertThrows(org.freekode.tp2intervals.infrastructure.PlatformException::class.java) {
            repository.saveTrainerRoadWorkoutsToCalendar(listOf(sourceForWrite(trainerRoadWorkout("Workout"))))
        }
    }

    @Test
    fun `invalid marker in a batch fails before creating any events`() {
        val api = RecordingClient()
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val valid =
            trainerRoadWorkout("Valid").let {
                it.copy(details = it.details.copy(description = "Warmup"))
            }
        val invalid = valid.copy(details = valid.details.copy(description = "//////////"))

        assertThrows(PlatformException::class.java) {
            repository.saveTrainerRoadWorkoutsToCalendar(listOf(valid, invalid))
        }
        assertTrue(api.createdRequests.isEmpty())
    }

    @Test
    fun `invalid TrainingPeaks workout prevents preview and all Intervals batch writes`() {
        val api = RecordingClient(events = emptyList())
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val day = LocalDate.of(2026, 11, 23)
        val valid =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Valid",
                    "Notes",
                    null,
                    null,
                    ExternalData.empty().withTrainingPeaks("1"),
                ),
                day,
                null,
            )
        val invalid =
            valid.copy(
                details =
                    valid.details.copy(
                        name = "Invalid",
                        description = "//////////\ntrainingPeaksId=999",
                        externalData = ExternalData.empty().withTrainingPeaks("2"),
                    ),
            )
        val source = mock(WorkoutRepository::class.java)
        `when`(source.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(source.getWorkoutsForReconciliation(day, day)).thenReturn(listOf(valid, invalid))
        val service = WorkoutService(listOf(source, repository), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )

        assertThrows(PlatformException::class.java) { service.previewTrainerRoadSync(request) }
        assertThrows(PlatformException::class.java) { service.copyWorkoutsC2C(request) }
        assertThrows(PlatformException::class.java) { repository.saveSyncedWorkouts(Platform.TRAINING_PEAKS, listOf(valid, invalid)) }
        assertTrue(api.createdRequests.isEmpty())
    }

    @Test
    fun `invalid marker in a later library batch fails before any workouts are created`() {
        val api = mock(IntervalsApiClient::class.java)
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val valid = sourceForWrite(trainerRoadWorkout("Valid"))
        val invalid = valid.copy(details = valid.details.copy(description = "//////////"))
        val library = LibraryContainer("Library", requireNotNull(valid.date), false, 0, ExternalData.empty().withIntervals("1"))

        assertThrows(PlatformException::class.java) {
            repository.saveWorkoutsToLibrary(library, List(10) { valid } + invalid)
        }
        org.mockito.Mockito.verifyNoInteractions(api)
    }

    @Test
    fun `valid library workouts remain batched after prevalidation`() {
        val api = RecordingClient()
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val valid = sourceForWrite(trainerRoadWorkout("Valid"))
        val library = LibraryContainer("Library", requireNotNull(valid.date), false, 0, ExternalData.empty().withIntervals("1"))

        repository.saveWorkoutsToLibrary(library, List(11) { valid })

        assertEquals(listOf(10, 1), api.workoutBatches.map { it.size })
        assertTrue(api.workoutBatches.flatten().all { valid.details.externalData.hasClearTrainerRoadId(it.description) })
    }

    @Test
    fun `reconciliation uses description identity without parsing workout structures`() {
        val api = mock(IntervalsApiClient::class.java)
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val event =
            objectMapper.readValue(
                """{"id":42,"name":"Edited","description":"No sync metadata","start_date_local":"2026-11-23T18:00:00","category":"WORKOUT","type":"Ride","workout_doc":{"target":"UNKNOWN","steps":[{}]}}""",
                IntervalsEventIdentityDTO::class.java,
            )
        val unrelated =
            objectMapper.readValue(
                """{"id":43,"name":"Other","description":"//////////\ntrainerRoadId","start_date_local":"2026-11-23T19:00:00","category":"WORKOUT","type":"Ride","workout_doc":{"target":"UNKNOWN","steps":[{}]}}""",
                IntervalsEventIdentityDTO::class.java,
            )
        val date = LocalDate.of(2026, 11, 23)
        `when`(api.getEventsForReconciliation("athleteId", date.toString(), date.toString()))
            .thenReturn(listOf(event, unrelated))

        val results = repository.getWorkoutsForReconciliation(date, date)

        assertEquals(2, results.size)
        assertEquals(null, results[0].details.externalData.trainerRoadId)
        assertEquals(null, results[0].structure)
        assertEquals(null, results[1].details.externalData.trainerRoadId)
    }

    @Test
    fun `ambiguous metadata blocks copies and stale deletions for every candidate ID`() {
        val ambiguousDescription = "//////////\ntrainerRoadId=1\n//////////\ntrainerRoadId=2"

        fun event(
            id: Int,
            description: String,
        ) = objectMapper.readValue(
            """{"id":$id,"name":"Workout","description":${objectMapper.writeValueAsString(
                description,
            )},"start_date_local":"2026-11-23T18:00:00","category":"WORKOUT","type":"Ride"}""",
            IntervalsEventIdentityDTO::class.java,
        )
        val api =
            RecordingClient(
                events =
                    listOf(
                        event(42, ambiguousDescription),
                        event(43, "//////////\ntrainerRoadId=1"),
                    ),
            )
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        val service = WorkoutService(listOf(source, repository), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )

        for (id in listOf("1", "2")) {
            val workout =
                Workout(
                    WorkoutDetails(
                        TrainingType.BIKE,
                        "Workout $id",
                        null,
                        null,
                        null,
                        ExternalData.empty().withTrainerRoad(id),
                    ),
                    day,
                    null,
                )
            `when`(source.getTrainerRoadReconciliationSource(day, day))
                .thenReturn(TrainerRoadReconciliationSource(listOf(workout), emptyList()))
            val result = service.copyWorkoutsC2C(request)
            assertEquals(0, result.copied)
            assertEquals(0, result.removed)
            assertTrue(result.skipped > 0)
            if (id == "1") {
                assertEquals(
                    setOf("42", "43"),
                    result.skippedWorkouts
                        .single()
                        .intervalsIds
                        .toSet(),
                )
            }
            assertEquals(0, service.copyWorkoutsC2C(request).copied)
        }
        assertTrue(api.createdRequests.isEmpty())
        assertTrue(api.updatedRequests.isEmpty())
        assertTrue(api.deletedEventIds.isEmpty())
        assertEquals(listOf(42L, 43L), api.getEventsForReconciliation("athleteId", day.toString(), day.toString()).map { it.id })
    }

    @Test
    fun `ambiguous marker on another date does not block a copy`() {
        val event =
            objectMapper.readValue(
                """{"id":42,"name":"Workout","description":"//////////\ntrainerRoadId=1\ntrainerRoadId=2","start_date_local":"2026-11-22T18:00:00","category":"WORKOUT","type":"Ride"}""",
                IntervalsEventIdentityDTO::class.java,
            )
        val api = RecordingClient(events = listOf(event))
        val repository = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("2"),
                ),
                day,
                null,
            )
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(source.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(listOf(workout), emptyList()))
        val service = WorkoutService(listOf(source, repository), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )

        assertEquals(1, service.copyWorkoutsC2C(request).copied)
        assertEquals(1, api.createdRequests.size)
        assertTrue(api.deletedEventIds.isEmpty())
    }

    @Test
    fun `creates Intervals events with source occurrence keys and keeps IDs in notes`() {
        val api = RecordingClient()
        val repo = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val tr =
            trainerRoadWorkout("TR").let {
                it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity("event-1")))
            }
        val tp =
            trainerRoadWorkout("TP").let {
                it.copy(details = it.details.copy(description = null, externalData = ExternalData.empty().withTrainingPeaks("456")))
            }
        repo.saveTrainerRoadWorkoutsToCalendar(listOf(tr))
        repo.saveSyncedWorkouts(Platform.TRAINING_PEAKS, listOf(tp))
        assertEquals(listOf("tp2i:v1:tr:event-1", "tp2i:v1:tp:456"), api.createdRequests.map { it.external_id })
        assertTrue(api.createdRequests[0].description.contains("trainerRoadActivityId=event-1"))
        assertTrue(api.createdRequests[1].description.contains("trainingPeaksId=456"))
    }

    @Test
    fun `TrainingPeaks Copy Once and regular sync create the same prefixed external ID`() {
        val api = RecordingClient()
        val repo = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val tp =
            trainerRoadWorkout("TP").let {
                it.copy(details = it.details.copy(description = null, externalData = ExternalData.empty().withTrainingPeaks("456")))
            }
        repo.saveSyncedWorkouts(Platform.TRAINING_PEAKS, listOf(tp))
        repo.createCopyOnceWorkout(Platform.TRAINING_PEAKS, tp)
        assertEquals(listOf("tp2i:v1:tp:456", "tp2i:v1:tp:456"), api.createdRequests.map { it.external_id })
        assertTrue(api.createdRequests.all { it.description.contains("trainingPeaksId=456") })
    }

    @Test
    fun `add missing recognizes raw IDs while mirror requires corroboration`() {
        val day = LocalDate.of(2026, 11, 23)
        val source = mock(WorkoutRepository::class.java)
        val workout =
            trainerRoadWorkout("TP").let {
                it.copy(details = it.details.copy(description = null, externalData = ExternalData.empty().withTrainingPeaks("456")))
            }
        `when`(source.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(source.getWorkoutsForReconciliation(day, day)).thenReturn(listOf(workout))

        fun event(
            id: Long,
            externalId: String,
            description: String? = null,
        ) = IntervalsEventIdentityDTO(
            id,
            "TP",
            description,
            LocalDateTime.of(2026, 11, 23, 18, 30),
            "WORKOUT",
            "Ride",
            external_id = externalId,
        )
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )
        for ((externalId, description, eligible) in listOf(
            Triple("456", null, false),
            Triple("456", "//////////\ntrainingPeaksId=456", true),
            Triple("tp2i:v1:tp:456", null, true),
        )) {
            val api = RecordingClient(events = listOf(event(42, externalId, description)))
            val repo = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
            val service = WorkoutService(listOf(source, repo), emptyList())
            val preview = service.previewTrainerRoadSync(request)
            assertEquals(0, preview.copied)
            assertEquals(1, preview.alreadySynced)
            val mirror =
                service.previewTrainerRoadSync(
                    request.copy(
                        trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                        allowStaleRemoval = true,
                    ),
                )
            assertEquals(0, mirror.copied)
            assertEquals(if (eligible) 1 else 0, mirror.updated + mirror.alreadySynced)
            if (!eligible) {
                assertEquals(SkippedSyncReason.UNVERIFIED_TRAININGPEAKS_EXTERNAL_ID, mirror.skippedWorkouts.single().reason)
                val target = repo.getWorkoutsForReconciliation(day, day).single()
                assertThrows(PlatformException::class.java) {
                    repo.updateSyncedWorkout(workout, target, Platform.TRAINING_PEAKS)
                }
                assertTrue(api.updatedRequests.isEmpty())
            }
            if (mirror.updated == 1) {
                service.copyWorkoutsC2C(
                    request.copy(
                        trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                        allowStaleRemoval = true,
                        expectedActions = mirror.previewActions,
                    ),
                )
                assertEquals(
                    externalId,
                    api.updatedRequests
                        .single()
                        .second.external_id,
                )
            }
        }
        val api = RecordingClient(events = listOf(event(42, "456"), event(43, "tp2i:v1:tp:456")))
        val service = WorkoutService(listOf(source, IntervalsWorkoutRepository(api, intervalsConfigurationRepository)), emptyList())
        for (mode in listOf(TrainerRoadSyncMode.ADD_MISSING, TrainerRoadSyncMode.MIRROR)) {
            val duplicate =
                service.previewTrainerRoadSync(
                    request.copy(
                        trainerRoadSyncMode = mode,
                        allowStaleRemoval = mode == TrainerRoadSyncMode.MIRROR,
                    ),
                )
            assertEquals(0, duplicate.copied)
            assertEquals(SkippedSyncReason.DUPLICATE_INTERVALS_ID, duplicate.skippedWorkouts.single().reason)
        }
    }

    @Test
    fun `conflicting raw TrainingPeaks ID is protected only for TrainingPeaks reconciliation`() {
        val event =
            IntervalsEventIdentityDTO(
                42,
                "TP",
                "//////////\ntrainingPeaksId=789\ntrainerRoadId=10\ntrainerRoadActivityId=occurrence",
                LocalDateTime.of(2026, 11, 23, 18, 30),
                "WORKOUT",
                "Ride",
                external_id = "456",
            )
        val repo = IntervalsWorkoutRepository(RecordingClient(events = listOf(event)), intervalsConfigurationRepository)
        val day = LocalDate.of(2026, 11, 23)
        val target = repo.getWorkoutsForReconciliation(day, day).single()
        assertFalse(target.protectedFromTrainerRoadSync)
        assertFalse(repo.hasExplicitSyncId(target, Platform.TRAINING_PEAKS))
        assertTrue(repo.hasExplicitSyncId(target, Platform.TRAINER_ROAD))
        val source = mock(WorkoutRepository::class.java)
        `when`(source.platform()).thenReturn(Platform.TRAINING_PEAKS)
        val service = WorkoutService(listOf(source, repo), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )
        for (id in listOf("456", "789")) {
            val workout =
                trainerRoadWorkout("TP").let {
                    it.copy(details = it.details.copy(description = null, externalData = ExternalData.empty().withTrainingPeaks(id)))
                }
            `when`(source.getWorkoutsForReconciliation(day, day)).thenReturn(listOf(workout))
            for (mode in listOf(TrainerRoadSyncMode.ADD_MISSING, TrainerRoadSyncMode.MIRROR)) {
                val preview =
                    service.previewTrainerRoadSync(
                        request.copy(
                            trainerRoadSyncMode = mode,
                            allowStaleRemoval = mode == TrainerRoadSyncMode.MIRROR,
                        ),
                    )
                assertEquals(0, preview.copied)
                assertTrue(preview.skippedWorkouts.isNotEmpty())
                assertTrue(preview.skippedWorkouts.all { it.reason == SkippedSyncReason.PROTECTED_EVENT })
            }
        }
    }

    @Test
    fun `Copy Once destination lookup returns only workout events with their external IDs`() {
        val date = LocalDate.of(2026, 11, 23)
        val workout =
            IntervalsEventIdentityDTO(
                42,
                "Workout",
                null,
                LocalDateTime.of(2026, 11, 23, 18, 30),
                "WORKOUT",
                "Ride",
                external_id = "123",
            )
        val note =
            IntervalsEventIdentityDTO(
                43,
                "Note",
                null,
                LocalDateTime.of(2026, 11, 23, 18, 30),
                "NOTE",
                null,
                external_id = "123",
            )
        val api = RecordingClient(events = listOf(workout, note))
        val repo = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)

        assertEquals(
            listOf(
                org.freekode.tp2intervals.domain.workout
                    .CopyOnceDestinationEvent("42", "Workout", date, "123"),
            ),
            repo.getCopyOnceDestinationEvents(date, date),
        )
    }

    @Test
    fun `moves a keyed event without changing its external key`() {
        val event =
            IntervalsEventIdentityDTO(
                42,
                "Workout",
                "//////////\ntrainerRoadId=123\ntrainerRoadActivityId=event-1",
                LocalDateTime.of(2026, 11, 23, 18, 30),
                "WORKOUT",
                "Ride",
                external_id = "tp2i:v1:tr:event-1",
            )
        val api = RecordingClient(events = listOf(event))
        val repo = IntervalsWorkoutRepository(api, intervalsConfigurationRepository)
        val target = repo.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        val source =
            trainerRoadWorkout("Workout").let {
                it.copy(
                    date = it.date!!.plusDays(1),
                    details =
                        it.details.copy(
                            description = null,
                            externalData = it.details.externalData.withTrainerRoadActivity("event-1"),
                        ),
                )
            }
        repo.updateSyncedWorkout(source, target)
        assertEquals(
            "tp2i:v1:tr:event-1",
            api.updatedRequests
                .single()
                .second.external_id,
        )
        assertEquals(
            "2026-11-24T18:30:00",
            api.updatedRequests
                .single()
                .second.start_date_local,
        )
    }

    @Test
    fun `protects an event when external key and notes disagree`() {
        val event =
            IntervalsEventIdentityDTO(
                42,
                "Workout",
                "//////////\ntrainerRoadId=123\ntrainerRoadActivityId=other",
                LocalDateTime.of(2026, 11, 23, 18, 30),
                "WORKOUT",
                "Ride",
                external_id = "tp2i:v1:tr:event-1",
            )
        val repo = IntervalsWorkoutRepository(RecordingClient(events = listOf(event)), intervalsConfigurationRepository)
        val workout = repo.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        assertTrue(workout.protectedFromTrainerRoadSync)
        assertFalse(repo.hasExplicitTrainerRoadId(workout))
    }

    private class RecordingClient(
        private val failDelete: Boolean = false,
        private val confirmUpdate: Boolean = true,
        private val confirmCreate: Boolean = true,
        private val events: List<IntervalsEventIdentityDTO> =
            listOf(
                IntervalsEventIdentityDTO(
                    42,
                    "Workout",
                    "//////////\ntrainerRoadId=123",
                    LocalDateTime.of(2026, 11, 23, 18, 30),
                    "WORKOUT",
                    "Ride",
                ),
            ),
        private val resolvedEvents: List<IntervalsEventDTO>? = null,
    ) : IntervalsApiClient by mock(IntervalsApiClient::class.java) {
        val deletedEventIds = mutableListOf<String>()
        val updatedRequests = mutableListOf<Pair<String, CreateEventRequestDTO>>()
        val createdRequests = mutableListOf<CreateEventRequestDTO>()
        val workoutBatches = mutableListOf<List<CreateWorkoutRequestDTO>>()

        override fun getEventsForReconciliation(
            athleteId: String,
            startDate: String,
            endDate: String,
        ) = events

        override fun getEventsForCopyOnceDuplicateCheck(
            athleteId: String,
            startDate: String,
            endDate: String,
        ) = events

        override fun getEvents(
            athleteId: String,
            startDate: String,
            endDate: String,
            powerRange: Float,
            hrRange: Float,
            paceRange: Float,
        ): List<IntervalsEventDTO> =
            resolvedEvents ?: events.map {
                IntervalsEventDTO(
                    it.id,
                    it.name,
                    it.description,
                    it.start_date_local,
                    it.category,
                    it.type,
                    it.moving_time,
                    it.icu_training_load,
                    null,
                    it.paired_activity_id,
                    it.external_id,
                )
            }

        override fun createWorkouts(
            athleteId: String,
            requests: List<CreateWorkoutRequestDTO>,
        ) {
            workoutBatches.add(requests)
        }

        override fun createEvent(
            athleteId: String,
            createEventRequestDTO: CreateEventRequestDTO,
        ): EventWriteResponseDTO? {
            createdRequests.add(createEventRequestDTO)
            return if (confirmCreate) EventWriteResponseDTO(42) else null
        }

        override fun deleteEvent(
            athleteId: String,
            eventId: String,
        ) {
            if (failDelete) throw IllegalStateException("delete failed")
            deletedEventIds.add(eventId)
        }

        override fun updateEvent(
            athleteId: String,
            eventId: String,
            request: CreateEventRequestDTO,
        ): EventWriteResponseDTO? {
            updatedRequests.add(eventId to request)
            return if (confirmUpdate) EventWriteResponseDTO(eventId.toLong()) else null
        }
    }

    private fun trainerRoadWorkout(name: String) =
        Workout(
            WorkoutDetails(
                TrainingType.BIKE,
                name,
                ExternalData.empty().withTrainerRoad("123").toSimpleString(),
                null,
                null,
                ExternalData.empty().withTrainerRoad("123"),
            ),
            LocalDate.of(2026, 11, 23),
            null,
        )

    private fun sourceForWrite(workout: Workout) = workout.copy(details = workout.details.copy(description = "Workout description"))

    private fun findWorkoutWithName(
        name: String,
        workouts: List<Workout>,
    ): Workout = workouts.find { it.details.name == name }!!

    private fun getIntervalsConfigurationRepository(): IntervalsConfigurationRepository {
        val repo = mock(IntervalsConfigurationRepository::class.java)
        `when`(repo.getConfiguration()).thenReturn(IntervalsConfiguration("apiKey", "athleteId", 0.1f, 0.2f, 0.3f))
        return repo
    }
}
