package org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout

import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import config.TestUtils
import config.captureLogs
import config.mock.ObjectMapperFactory
import config.mock.TrainingPeaksApiClientMock
import feign.FeignException
import feign.Request
import feign.Response
import org.freekode.tp2intervals.app.workout.CopyFromCalendarToCalendarRequest
import org.freekode.tp2intervals.app.workout.TrainerRoadSyncMode
import org.freekode.tp2intervals.app.workout.WorkoutService
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.domain.workout.structure.MultiStep
import org.freekode.tp2intervals.domain.workout.structure.SingleStep
import org.freekode.tp2intervals.domain.workout.structure.StepLength
import org.freekode.tp2intervals.domain.workout.structure.StepTarget
import org.freekode.tp2intervals.domain.workout.structure.WorkoutStructure
import org.freekode.tp2intervals.infrastructure.CatchFeignExceptionAspect
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.IntervalsApiClient
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfiguration
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.CreateEventRequestDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.EventWriteResponseDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.FromIntervalsWorkoutConverter
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsEventDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsEventIdentityDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsWorkoutRepository
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.ToIntervalsWorkoutConverter
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.TrainingPeaksApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.TrainingPeaksReconciliationApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration.TrainingPeaksConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.library.TPWorkoutLibraryRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.plan.TrainingPeaksPlanCoachApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.plan.TrainingPeaksPlanRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.user.TrainingPeaksUser
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.user.TrainingPeaksUserRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.structure.ToTPStructureConverter
import org.freekode.tp2intervals.rest.RestResponseEntityExceptionHandler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.util.ResourceUtils
import org.springframework.web.context.request.ServletWebRequest
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class TrainingPeaksWorkoutRepositoryTest {
    private val objectMapper = ObjectMapperFactory.objectMapper()

    private val trainingPeaksUserRepository = trainingPeaksUserRepository()

    @Test
    fun `calendar feed copy retains planned duration load and isolated identity`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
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

        assertEquals(
            1.25,
            api.workouts
                .single()
                .path("totalTimePlanned")
                .asDouble(),
        )
        assertEquals(
            65,
            api.workouts
                .single()
                .path("tssPlanned")
                .asInt(),
        )
        val target = repository.getWorkoutsForReconciliation(day, day).single()
        assertTrue(repository.hasExplicitSyncId(target, Platform.TRAINER_ROAD_CALENDAR))
        assertTrue(repository.isSyncedWorkoutUpToDate(source, target, Platform.TRAINER_ROAD_CALENDAR))
        assertFalse(repository.hasExplicitTrainerRoadId(target))
    }

    @Test
    fun `calendar feed comparison ignores collapsed spaces but detects changed text`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.now()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Ride (from calendar)",
                    "TSS 52.  Description: Steady ride",
                    Duration.ofMinutes(60),
                    52,
                    ExternalData.empty().withTrainerRoadCalendar("calendar-id"),
                ),
                day,
                null,
            )
        repository.saveSyncedWorkouts(Platform.TRAINER_ROAD_CALENDAR, listOf(source))
        val saved = api.workouts.single()
        saved.put("description", saved.path("description").asString().replace("52.  Description", "52. Description"))
        val target = repository.getWorkoutsForReconciliation(day, day).single()

        assertTrue(repository.isSyncedWorkoutUpToDate(source, target, Platform.TRAINER_ROAD_CALENDAR))
        val changed = source.copy(details = source.details.copy(description = "TSS 52.  Description: Hard ride"))
        assertFalse(repository.isSyncedWorkoutUpToDate(changed, target, Platform.TRAINER_ROAD_CALENDAR))
    }

    @Test
    fun `calendar mirror preserves linked identities and copy once markers`() {
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "10", Platform.INTERVALS, "athlete", "42").toString()
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\nintervalsId=42\ntrainerRoadId=123\ntrainerRoadActivityId=event-1\ntrainerRoadCalendarId=calendar-id\n$marker",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoadCalendar("calendar-id"),
                ),
                day,
                null,
            )

        assertTrue(repository.isSyncedWorkoutUpToDate(source, existing, Platform.TRAINER_ROAD_CALENDAR))
        val laterMarker = CopyOnceMarker(Platform.TRAINING_PEAKS, "10", Platform.INTERVALS, "other", "43").toString()
        api.workout.put("description", api.workout.path("description").asString() + "\n$laterMarker")
        val changed = source.copy(details = source.details.copy(name = "Changed"))
        repository.updateSyncedWorkout(changed, existing, Platform.TRAINER_ROAD_CALENDAR)
        val updated = repository.getWorkoutsForReconciliation(day, day).single()
        assertEquals("42", updated.details.externalData.intervalsId)
        assertEquals("123", updated.details.externalData.trainerRoadId)
        assertEquals("event-1", updated.details.externalData.trainerRoadActivityId)
        assertTrue(updated.details.description!!.contains(marker))
        assertTrue(updated.details.description.contains(laterMarker))
        assertTrue(repository.isSyncedWorkoutUpToDate(changed, updated, Platform.TRAINER_ROAD_CALENDAR))
    }

    @Test
    fun `calendar mirror refuses malformed copy once markers instead of deleting them`() {
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\ntrainerRoadCalendarId=calendar-id\ntp2i-copy-once:invalid",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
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
            repository.updateSyncedWorkout(source, existing, Platform.TRAINER_ROAD_CALENDAR)
        }
        assertEquals(0, api.updates)
    }

    @Test
    fun `calendar mirror refuses a conflicting fresh linked identity`() {
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\nintervalsId=42\ntrainerRoadCalendarId=calendar-id",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val target = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Changed",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoadCalendar("calendar-id").withIntervals("42"),
                ),
                day,
                null,
            )
        api.workout.put("description", "//////////\nintervalsId=99\ntrainerRoadCalendarId=calendar-id")

        assertThrows(PlatformException::class.java) {
            repository.updateSyncedWorkout(source, target, Platform.TRAINER_ROAD_CALENDAR)
        }
        assertEquals(0, api.updates)
    }

    @Test
    fun `calendar metrics survive create and update without clearing absent fields`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val day = LocalDate.now()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Ride (from calendar)",
                    "TSS 52.75, IF 0.72, kJ(Cal) 531.25",
                    Duration.ofMinutes(60),
                    53,
                    ExternalData.empty().withTrainerRoadCalendar("calendar-id"),
                    calendarMetrics = WorkoutDetails.CalendarMetrics(52.75, 0.72, 531.25),
                ),
                day,
                null,
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        repository.saveSyncedWorkouts(Platform.TRAINER_ROAD_CALENDAR, listOf(source))
        val saved = api.workouts.single()
        assertEquals(52.75, saved.path("tssPlanned").asDouble())
        assertEquals(0.72, saved.path("ifPlanned").asDouble())
        assertEquals(531.25, saved.path("energyPlanned").asDouble())
        assertTrue(
            repository.isSyncedWorkoutUpToDate(
                source,
                repository.getWorkoutsForReconciliation(day, day).single(),
                Platform.TRAINER_ROAD_CALENDAR,
            ),
        )

        val updateApi = FakeReconciliationClient(saved.deepCopy().put("coachComments", "Keep this"))
        val updateRepository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = updateApi)
        val changed =
            source.copy(
                details =
                    source.details.copy(
                        calendarMetrics = WorkoutDetails.CalendarMetrics(53.25, 0.8, 550.5),
                    ),
            )
        var target = updateRepository.getWorkoutsForReconciliation(day, day).single()
        assertFalse(updateRepository.isSyncedWorkoutUpToDate(changed, target, Platform.TRAINER_ROAD_CALENDAR))
        updateRepository.updateSyncedWorkout(changed, target, Platform.TRAINER_ROAD_CALENDAR)
        target = updateRepository.getWorkoutsForReconciliation(day, day).single()
        assertTrue(updateRepository.isSyncedWorkoutUpToDate(changed, target, Platform.TRAINER_ROAD_CALENDAR))
        assertEquals("Keep this", updateApi.workout.path("coachComments").asString())

        val withoutMetrics =
            changed.copy(
                details =
                    changed.details.copy(
                        name = "Renamed",
                        load = null,
                        calendarMetrics = WorkoutDetails.CalendarMetrics(),
                    ),
            )
        updateRepository.updateSyncedWorkout(withoutMetrics, target, Platform.TRAINER_ROAD_CALENDAR)
        assertEquals(53.25, updateApi.workout.path("tssPlanned").asDouble())
        assertEquals(0.8, updateApi.workout.path("ifPlanned").asDouble())
        assertEquals(550.5, updateApi.workout.path("energyPlanned").asDouble())
        assertTrue(
            updateRepository.isSyncedWorkoutUpToDate(
                withoutMetrics,
                updateRepository.getWorkoutsForReconciliation(day, day).single(),
                Platform.TRAINER_ROAD_CALENDAR,
            ),
        )
    }

    @Test
    fun `calendar create reports metrics not retained by TrainingPeaks`() {
        val api =
            MutableCalendarClient().apply {
                loseFirstResponse = false
                omitEnergyOnRead = true
            }
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Ride",
                    null,
                    Duration.ofMinutes(60),
                    53,
                    ExternalData.empty().withTrainerRoadCalendar("calendar-id"),
                    calendarMetrics = WorkoutDetails.CalendarMetrics(52.75, 0.72, 531.25),
                ),
                LocalDate.now(),
                null,
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        assertThrows(PlatformException::class.java) {
            repository.saveSyncedWorkouts(Platform.TRAINER_ROAD_CALENDAR, listOf(source))
        }
        assertEquals(1, api.workouts.size)
    }

    @Test
    fun `ordinary TrainingPeaks request omits calendar metrics`() {
        val workout =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Ride", null, Duration.ofMinutes(60), 52, ExternalData.empty()),
                LocalDate.now(),
                null,
            )
        val json = objectMapper.valueToTree<JsonNode>(CreateTPWorkoutRequestDTO.planWorkout("123", workout, null))
        assertFalse(json.has("ifPlanned"))
        assertFalse(json.has("energyPlanned"))
        assertEquals(52, json.path("tssPlanned").asInt())
    }

    @Test
    fun `copy once appends and verifies a TrainingPeaks source note while preserving other fields`() {
        val original = reconciliationWorkout().put("coachComments", "Keep this")
        val api = FakeReconciliationClient(original)
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val source = repository.getWorkoutsForReconciliation(day, day).single()
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "10", Platform.INTERVALS, "i123", "42")

        repository.appendCopyOnceMarker(source, marker)

        assertEquals("//////////\ntrainerRoadId=1\n$marker", api.workout.path("description").asString())
        assertEquals("Keep this", api.workout.path("coachComments").asString())
        assertEquals(1, api.updates)
    }

    @Test
    fun `copy once refuses to overwrite a changed TrainingPeaks source note`() {
        val api = FakeReconciliationClient(reconciliationWorkout())
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val source = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        api.workout.put("description", "Changed elsewhere")

        assertThrows(PlatformException::class.java) {
            repository.appendCopyOnceMarker(source, CopyOnceMarker(Platform.TRAINING_PEAKS, "10", Platform.INTERVALS, "i123", "42"))
        }
        assertEquals(0, api.updates)
    }

    @Test
    fun `missing structure is quiet but invalid structure still warns`() {
        val converter = TPToWorkoutConverter()
        val missing = reconciliationWorkout()
        val empty = reconciliationWorkout().set("structure", objectMapper.readTree("""{"structure":[]}"""))
        val malformed =
            reconciliationWorkout().set(
                "structure",
                objectMapper.readTree(
                    """{"primaryIntensityMetric":"percentOfFtp","structure":[{"type":"step","steps":[{"targets":[{"minValue":50}]}]}]}""",
                ),
            )

        val messages =
            captureLogs(TPToWorkoutConverter::class.java) {
                for (json in listOf(missing, empty, malformed)) {
                    val dto = objectMapper.treeToValue(json, TPWorkoutCalendarResponseDTO::class.java)
                    assertEquals(null, converter.toWorkout(dto).structure)
                }
            }

        assertEquals(1, messages.count { it.contains("Could not convert TrainingPeaks workout structure") })
    }

    @Test
    fun `comparison logs the first changed field without workout content`() {
        val api = FakeReconciliationClient(reconciliationWorkout())
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val target = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    "Private description",
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1"),
                ),
                day,
                null,
            )

        val messages =
            captureLogs(TrainingPeaksWorkoutRepository::class.java) {
                assertFalse(repository.isTrainerRoadWorkoutUpToDate(source, target))
            }

        assertEquals(listOf("TrainingPeaks sync comparison differs: description"), messages)
        assertFalse(messages.any { it.contains("Private description") })
    }

    @Test
    fun `ordinary calendar sync translates TrainingPeaks write failures through the proxy`() {
        var status = 402
        val api =
            mock(TrainingPeaksApiClient::class.java) { invocation ->
                if (invocation.method.name == "createAndPlanWorkout") {
                    val request =
                        Request.create(
                            Request.HttpMethod.POST,
                            "https://example.invalid/synthetic-account",
                            emptyMap(),
                            null,
                            StandardCharsets.UTF_8,
                            null,
                        )
                    val response =
                        Response
                            .builder()
                            .status(status)
                            .reason("failure")
                            .request(request)
                            .body("synthetic response body", StandardCharsets.UTF_8)
                            .build()
                    throw FeignException.errorStatus("createAndPlanWorkout", response)
                }
                org.mockito.Answers.RETURNS_DEFAULTS
                    .answer(invocation)
            }
        val factory = AspectJProxyFactory(trainingPeaksWorkoutRepository(api))
        factory.setProxyTargetClass(true)
        factory.addAspect(CatchFeignExceptionAspect())
        val target = factory.getProxy<WorkoutRepository>()
        val source = mock(WorkoutRepository::class.java)
        val date = LocalDate.of(2026, 11, 26)
        val workout =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Workout", null, null, null, ExternalData.empty()),
                date,
                null,
            )
        `when`(source.platform()).thenReturn(Platform.INTERVALS)
        `when`(source.getWorkoutsFromCalendar(date, date)).thenReturn(listOf(workout))
        val service = WorkoutService(listOf(source, target), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                date,
                date,
                listOf(TrainingType.BIKE),
                false,
                Platform.INTERVALS,
                Platform.TRAINING_PEAKS,
            )

        val error = assertThrows(PlatformException::class.java) { service.copyWorkoutsC2C(request) }
        val response =
            RestResponseEntityExceptionHandler()
                .platformException(error, ServletWebRequest(MockHttpServletRequest()))
        assertEquals(Platform.TRAINING_PEAKS.title, response.body!!.platform)
        assertEquals(
            "HTTP 402: Planning future workouts may require TrainingPeaks Premium. " +
                "Try syncing today instead. " +
                "Check your calendar before retrying, as some workouts may already have been synced.",
            response.body!!.message,
        )
        status = 401
        assertEquals("Access denied", assertThrows(PlatformException::class.java) { service.copyWorkoutsC2C(request) }.message)
        status = 500
        assertEquals(
            "HTTP request failed with status 500",
            assertThrows(PlatformException::class.java) {
                service.copyWorkoutsC2C(request)
            }.message,
        )
    }

    @Test
    fun `should parse swim workout with distance based steps`() {
        // when
        val trainingPeaksApiClient =
            TrainingPeaksApiClientMock(
                objectMapper,
                ResourceUtils.getFile("classpath:tp-calendar-workout-distant-steps.json").inputStream(),
            )
        val trainingPeaksWorkoutRepository = trainingPeaksWorkoutRepository(trainingPeaksApiClient)
        val workouts =
            trainingPeaksWorkoutRepository.getWorkoutsFromCalendar(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 1))

        // then
        assertTrue(workouts.isNotEmpty())

        val workout = workouts[0]
        val structure = workout.structure!!

        assertEquals(TrainingType.SWIM, workout.details.type)
        assertEquals(WorkoutStructure.TargetUnit.PACE_PERCENTAGE, structure.target)
        assertEquals(8, structure.steps.size)

        val multiStep1 = (structure.steps[0] as MultiStep)
        assertEquals(3, multiStep1.steps.size)
        TestUtils.assertStep(multiStep1.steps[0], 50, StepLength.LengthUnit.METERS, 75, 75)

        TestUtils.assertStep(structure.steps[1] as SingleStep, 10, StepLength.LengthUnit.SECONDS, 0, 0)
        TestUtils.assertStep(structure.steps[3] as SingleStep, 200, StepLength.LengthUnit.METERS, 75, 75)

        val multiStep2 = (structure.steps[4] as MultiStep)
        assertEquals(2, multiStep2.steps.size)
        TestUtils.assertStep(multiStep2.steps[0], 50, StepLength.LengthUnit.METERS, 90, 90)
        TestUtils.assertStep(multiStep2.steps[1], 10, StepLength.LengthUnit.SECONDS, 0, 0)
    }

    @Test
    fun `should parse workout with null title`() {
        // when
        val trainingPeaksApiClient =
            TrainingPeaksApiClientMock(
                objectMapper,
                ResourceUtils.getFile("classpath:tp-calendar-workout-null-title.json").inputStream(),
            )
        val trainingPeaksWorkoutRepository = trainingPeaksWorkoutRepository(trainingPeaksApiClient)
        val workouts =
            trainingPeaksWorkoutRepository.getWorkoutsFromCalendar(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 1))

        // then
        assertTrue(workouts.isNotEmpty())

        val workout = workouts[0]
        val structure = workout.structure!!

        assertEquals(TrainingType.BIKE, workout.details.type)
        assertEquals(WorkoutStructure.TargetUnit.FTP_PERCENTAGE, structure.target)
        assertEquals(10, structure.steps.size)
    }

    @Test
    fun `finds library workout when only one external id is supplied`() {
        val library = mock(TPWorkoutLibraryRepository::class.java)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainingPeaks("123").withTrainerRoad("456"),
                ),
                LocalDate.of(2026, 11, 23),
                null,
            )
        `when`(library.getAllWorkouts()).thenReturn(listOf(workout))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), library)

        assertEquals(workout, repository.getWorkoutFromLibrary(ExternalData.empty().withTrainingPeaks("123")))
    }

    @Test
    fun `library lookup prioritizes the selected TrainingPeaks ID over shared source IDs`() {
        val library = mock(TPWorkoutLibraryRepository::class.java)
        val first =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "First",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainingPeaks("1").withTrainerRoad("456"),
                ),
                null,
                null,
            )
        val selected =
            first.copy(
                details =
                    first.details.copy(
                        name = "Selected",
                        externalData = ExternalData.empty().withTrainingPeaks("2").withTrainerRoad("456"),
                    ),
            )
        `when`(library.getAllWorkouts()).thenReturn(listOf(first, selected))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), library)

        assertEquals(selected, repository.getWorkoutFromLibrary(selected.details.externalData))
    }

    @Test
    fun `reconciliation protects completed and incomplete status workouts`() {
        val api = mock(TrainingPeaksReconciliationApiClient::class.java)
        val planned = reconciliationWorkout().put("startTimePlanned", "2026-11-23T07:30:00")
        val noPlannedTime = reconciliationWorkout().putNull("startTimePlanned")
        val completed = reconciliationWorkout().put("completed", true)
        val actual = reconciliationWorkout().put("totalTime", 1.0)
        val actualStart = reconciliationWorkout().put("startTime", "2026-11-23T09:00:00")
        val unknown = reconciliationWorkout().apply { remove("completed") }
        val unknownTime = reconciliationWorkout().apply { remove("startTimePlanned") }
        val invalidTime = reconciliationWorkout().put("startTimePlanned", "invalid")
        val numericTime = reconciliationWorkout().put("startTimePlanned", 123)
        val wrongDay = reconciliationWorkout().put("startTimePlanned", "2026-11-24T07:30:00")
        `when`(api.getWorkouts("123", "2026-11-23", "2026-11-23"))
            .thenReturn(
                listOf(
                    planned,
                    noPlannedTime,
                    completed,
                    actual,
                    actualStart,
                    unknown,
                    unknownTime,
                    invalidTime,
                    numericTime,
                    wrongDay,
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)

        val workouts = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23))

        assertTrue(repository.hasExplicitTrainerRoadId(workouts[0]))
        assertTrue(repository.hasExplicitTrainerRoadId(workouts[1]))
        workouts.drop(2).forEach { assertFalse(repository.hasExplicitTrainerRoadId(it)) }
    }

    @Test
    fun `rechecks completion before deleting a marked workout`() {
        val api = mock(TrainingPeaksReconciliationApiClient::class.java)
        val planned = reconciliationWorkout()
        val completed = reconciliationWorkout().put("completed", true)
        `when`(api.getWorkouts("123", "2026-11-23", "2026-11-23")).thenReturn(listOf(planned))
        `when`(api.getWorkout("123", "10")).thenReturn(completed)
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val workout = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()

        assertThrows(PlatformException::class.java) { repository.deleteSyncedWorkout(workout) }
        verify(api, never()).deleteWorkout("123", "10")
    }

    @Test
    fun `rechecks completion before updating a marked workout`() {
        val api = mock(TrainingPeaksReconciliationApiClient::class.java)
        `when`(api.getWorkouts("123", "2026-11-23", "2026-11-23")).thenReturn(listOf(reconciliationWorkout()))
        `when`(api.getWorkout("123", "10")).thenReturn(reconciliationWorkout().put("completed", true))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val existing = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        val source = existing.copy(details = existing.details.copy(name = "Changed", description = null))

        assertThrows(PlatformException::class.java) { repository.updateSyncedWorkout(source, existing) }
        verify(api).getWorkouts("123", "2026-11-23", "2026-11-23")
        verify(api).getWorkout("123", "10")
        verifyNoMoreInteractions(api)
    }

    @Test
    fun `reconciles an Intervals marker on TrainingPeaks with fresh ownership checks`() {
        val api = FakeReconciliationClient(reconciliationWorkout().put("description", "//////////\nintervalsId=42"))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source = existing.copy(details = existing.details.copy(name = "Updated from Intervals"))

        assertTrue(repository.hasExplicitSyncId(existing, Platform.INTERVALS))
        assertFalse(repository.isSyncedWorkoutUpToDate(source, existing, Platform.INTERVALS))
        repository.updateSyncedWorkout(source, existing, Platform.INTERVALS)
        val updated = repository.getWorkoutsForReconciliation(day, day).single()
        assertTrue(repository.isSyncedWorkoutUpToDate(source, updated, Platform.INTERVALS))
        repository.deleteSyncedWorkout(updated, Platform.INTERVALS)

        assertEquals(1, api.updates)
        assertEquals(1, api.deletes)
        assertTrue(
            api.workout
                .path("description")
                .asString()
                .contains("intervalsId=42"),
        )
    }

    @Test
    fun `syncs an Intervals workout with an indented multi-id marker to TrainingPeaks`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val oldData = ExternalData.empty().withTrainingPeaks("456").withTrainerRoad("123")
        val source =
            FromIntervalsWorkoutConverter(
                IntervalsEventDTO(
                    42,
                    "Workout",
                    "Description\n${oldData.toSimpleString()}\nAdditional text",
                    LocalDateTime.of(2026, 11, 23, 12, 0),
                    "WORKOUT",
                    "Ride",
                    null,
                    null,
                    null,
                ),
            ).toWorkout()

        repository.saveSyncedWorkouts(Platform.INTERVALS, listOf(source))

        val description =
            api.workouts
                .single()
                .path("description")
                .asString()
        assertTrue(description.contains("Description"))
        assertTrue(description.contains("Additional text"))
        assertTrue(source.details.externalData.hasClearId(Platform.INTERVALS, description))
        assertTrue(source.details.externalData.hasClearTrainerRoadId(description))
        assertTrue(ExternalData.idsInDescription(Platform.TRAINING_PEAKS, description).isEmpty())
        assertEquals(1, description.split(ExternalData.EXTERNAL_DATA_DESCRIPTION_SEPARATOR).size - 1)
        val copied = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        assertEquals("11", copied.details.externalData.trainingPeaksId)
        val reverseDescription = ToIntervalsWorkoutConverter().createEventRequestDTO(copied).description
        assertEquals(setOf("11"), ExternalData.idsInDescription(Platform.TRAINING_PEAKS, reverseDescription))
        assertTrue(ExternalData.idsInDescription(Platform.INTERVALS, reverseDescription).isEmpty())
    }

    @Test
    fun `both cross-platform syncs handle independently created TrainerRoad copies`() {
        val day = LocalDate.of(2026, 11, 23)
        val source = mock(WorkoutRepository::class.java)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    "Description",
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("123"),
                ),
                day,
                null,
            )
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(source.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(listOf(workout), emptyList()))
        val intervalsApi = MutableIntervalsCalendarClient()
        val intervalsConfig = mock(IntervalsConfigurationRepository::class.java)
        `when`(intervalsConfig.getConfiguration()).thenReturn(IntervalsConfiguration("key", "athlete", 0.1f, 0.2f, 0.3f))
        val intervals = IntervalsWorkoutRepository(intervalsApi, intervalsConfig)
        val tpApi = MutableCalendarClient().apply { loseFirstResponse = false }
        val trainingPeaks = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = tpApi)
        val service = WorkoutService(listOf(source, intervals, trainingPeaks), emptyList())

        fun request(
            from: Platform,
            to: Platform,
        ) = CopyFromCalendarToCalendarRequest(
            day,
            day,
            listOf(TrainingType.BIKE),
            true,
            from,
            to,
            trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
        )

        fun sync(
            from: Platform,
            to: Platform,
            expectedCopies: Int,
        ) {
            val request = request(from, to)
            val preview = service.previewTrainerRoadSync(request)
            assertEquals(expectedCopies, preview.copied)
            assertEquals(preview, service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions)))
        }

        sync(Platform.TRAINER_ROAD, Platform.INTERVALS, 1)
        sync(Platform.TRAINER_ROAD, Platform.TRAINING_PEAKS, 1)
        sync(Platform.TRAINING_PEAKS, Platform.INTERVALS, 1)
        sync(Platform.INTERVALS, Platform.TRAINING_PEAKS, 1)

        assertEquals(2, intervalsApi.events.size)
        assertEquals(2, tpApi.workouts.size)
        val reversePreview = service.previewTrainerRoadSync(request(Platform.INTERVALS, Platform.TRAINING_PEAKS))
        assertEquals(0, reversePreview.copied)
        assertEquals(1, reversePreview.alreadySynced)
        assertEquals(1, reversePreview.skipped)
        val reverseMirror =
            service.previewTrainerRoadSync(
                request(Platform.INTERVALS, Platform.TRAINING_PEAKS).copy(
                    trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                    allowStaleRemoval = true,
                ),
            )
        assertEquals(0, reverseMirror.copied)
        assertEquals(0, reverseMirror.updated)
        assertEquals(0, reverseMirror.removed)
        assertEquals(1, reverseMirror.alreadySynced)
        assertEquals(1, reverseMirror.skipped)
        val forwardPreview = service.previewTrainerRoadSync(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(1, forwardPreview.copied)
        assertEquals(1, forwardPreview.alreadySynced)
    }

    @Test
    fun `mirror ignores provider whitespace normalization but detects description changes`() {
        val api = FakeReconciliationClient(reconciliationWorkout().put("description", "//////////\nintervalsId=42"))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                existing.details.copy(
                    description = "First line\n\nSecond line",
                    externalData = ExternalData.empty().withIntervals("42").withTrainerRoad("123"),
                ),
                day,
                WorkoutStructure(
                    WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
                    listOf(
                        SingleStep("Ramp", StepLength.seconds(300), StepTarget(50, 80), null, true),
                        MultiStep(null, 2, listOf(SingleStep("Work", StepLength.seconds(60), StepTarget(90, 90), null, false))),
                    ),
                ),
            )

        repository.updateSyncedWorkout(source, existing, Platform.INTERVALS)
        val description = api.workout.path("description").asString()
        api.workout.put(
            "description",
            description
                .replace("\n\n", "\n\n\n\n")
                .lines()
                .joinToString("\r\n") { "  ${it.trim()}  " },
        )
        val readBack = repository.getWorkoutsForReconciliation(day, day).single()
        assertTrue(repository.isSyncedWorkoutUpToDate(source, readBack, Platform.INTERVALS))
        val changed = source.copy(details = source.details.copy(description = "First line\n\nChanged line"))
        assertFalse(repository.isSyncedWorkoutUpToDate(changed, readBack, Platform.INTERVALS))
    }

    @Test
    fun `invalid Intervals workout prevents preview and all TrainingPeaks batch writes`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val valid =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Valid",
                    "Notes",
                    null,
                    null,
                    ExternalData.empty().withIntervals("42"),
                ),
                day,
                null,
            )
        val invalid =
            valid.copy(
                details =
                    valid.details.copy(
                        name = "Invalid",
                        description = "//////////\nintervalsId=999",
                        externalData = ExternalData.empty().withIntervals("43"),
                    ),
            )
        val source = mock(WorkoutRepository::class.java)
        `when`(source.platform()).thenReturn(Platform.INTERVALS)
        `when`(source.getWorkoutsForReconciliationSource(day, day, listOf(TrainingType.BIKE))).thenReturn(listOf(valid, invalid))
        val service = WorkoutService(listOf(source, repository), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.INTERVALS,
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )

        assertThrows(PlatformException::class.java) { service.previewTrainerRoadSync(request) }
        assertThrows(PlatformException::class.java) { service.copyWorkoutsC2C(request) }
        assertThrows(PlatformException::class.java) { repository.saveSyncedWorkouts(Platform.INTERVALS, listOf(valid, invalid)) }
        assertEquals(0, api.creates)
    }

    @Test
    fun `additional actual metrics protect workouts and are rechecked before writes`() {
        val api = FakeReconciliationClient(reconciliationWorkout())
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source = existing.copy(details = existing.details.copy(name = "Changed", description = null))
        val original = api.workout.deepCopy()
        val sourceRepository = mock(WorkoutRepository::class.java)
        `when`(sourceRepository.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(sourceRepository.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(listOf(source), emptyList()))
        val service = WorkoutService(listOf(sourceRepository, repository), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )

        for (field in listOf("heartRateAverage", "normalizedPowerActual", "cadenceMaximum", "rpe")) {
            api.workout.put(field, 140)
            assertFalse(repository.hasExplicitTrainerRoadId(repository.getWorkoutsForReconciliation(day, day).single()))
            val result = service.copyWorkoutsC2C(request)
            assertEquals(1, result.skipped)
            assertEquals(0, result.updated)
            assertEquals(0, result.removed)
            assertThrows(PlatformException::class.java) { repository.updateSyncedWorkout(source, existing) }
            assertThrows(PlatformException::class.java) { repository.deleteSyncedWorkout(existing) }
            api.workout.remove(field)
        }
        assertEquals(0, api.updates)
        assertEquals(0, api.deletes)
        assertEquals(original, api.workout)
        assertTrue(repository.hasExplicitTrainerRoadId(repository.getWorkoutsForReconciliation(day, day).single()))
    }

    @Test
    fun `updates marked planned workouts without replacing unrelated fields`() {
        val api = FakeReconciliationClient(reconciliationWorkout().put("coachComments", "Keep this"))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val existing = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        val source =
            Workout(
                WorkoutDetails(TrainingType.VIRTUAL_BIKE, "New name", null, null, null, ExternalData.empty().withTrainerRoad("1")),
                existing.date,
                null,
            )

        repository.updateSyncedWorkout(source, existing)

        assertEquals("New name", api.workout.path("title").asString())
        assertEquals("Keep this", api.workout.path("coachComments").asString())
        val updated = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        assertTrue(repository.isTrainerRoadWorkoutUpToDate(source, updated))
    }

    @Test
    fun `TrainerRoad mirror preserves Intervals identity and does not repeat unchanged updates`() {
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "10", Platform.INTERVALS, "athlete", "42").toString()
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\nintervalsId=42\ntrainerRoadId=1\n$marker",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Workout", null, null, null, ExternalData.empty().withTrainerRoad("1")),
                day,
                null,
            )

        assertTrue(repository.isTrainerRoadWorkoutUpToDate(source, existing))
        val changed = source.copy(details = source.details.copy(name = "Updated"))
        repository.updateSyncedWorkout(changed, existing)
        val updated = repository.getWorkoutsForReconciliation(day, day).single()

        assertEquals("42", updated.details.externalData.intervalsId)
        assertTrue(updated.details.description!!.contains(marker))
        assertTrue(repository.hasExplicitSyncId(updated, Platform.INTERVALS))
        assertTrue(repository.isTrainerRoadWorkoutUpToDate(changed, updated))
        assertEquals(1, api.updates)
    }

    @Test
    fun `TrainerRoad update preserves the freshly read Intervals identity`() {
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\nintervalsId=42\ntrainerRoadId=1",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Updated", null, null, null, ExternalData.empty().withTrainerRoad("1")),
                day,
                null,
            )
        api.workout.put("description", "//////////\nintervalsId=43\ntrainerRoadId=1")

        repository.updateSyncedWorkout(source, existing)

        val updated = repository.getWorkoutsForReconciliation(day, day).single()
        assertEquals("43", updated.details.externalData.intervalsId)
        assertTrue(repository.isTrainerRoadWorkoutUpToDate(source, updated))
    }

    @Test
    fun `TrainerRoad update rejects a conflicting Intervals identity`() {
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\nintervalsId=42\ntrainerRoadId=1",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Updated",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1").withIntervals("43"),
                ),
                day,
                null,
            )

        assertThrows(PlatformException::class.java) { repository.updateSyncedWorkout(source, existing) }
        assertEquals(0, api.updates)
    }

    @Test
    fun `TrainerRoad update rechecks occurrence IDs and leaves a conflicting target unchanged`() {
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\nintervalsId=42\ntrainerRoadId=1\ntrainerRoadActivityId=original",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Changed",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1").withTrainerRoadActivity("original"),
                ),
                day,
                null,
            )
        api.workout.put("description", "//////////\nintervalsId=42\ntrainerRoadId=1\ntrainerRoadActivityId=replaced")

        assertThrows(PlatformException::class.java) { repository.updateSyncedWorkout(source, existing) }
        assertEquals(0, api.updates)
        assertTrue(
            api.workout
                .path("description")
                .asString()
                .contains("trainerRoadActivityId=replaced"),
        )
    }

    @Test
    fun `sync skips a conflicting TrainingPeaks occurrence while copying unrelated workouts`() {
        for (mode in listOf(TrainerRoadSyncMode.ADD_MISSING, TrainerRoadSyncMode.MIRROR)) {
            val api =
                MutableCalendarClient().apply {
                    loseFirstResponse = false
                    workouts.add(
                        reconciliationWorkout().put(
                            "description",
                            "//////////\nintervalsId=42\ntrainerRoadId=1\ntrainerRoadActivityId=old",
                        ),
                    )
                }
            val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
            val day = LocalDate.of(2026, 11, 23)
            val source = mock(WorkoutRepository::class.java)
            val workouts =
                listOf("1", "2").map { id ->
                    Workout(
                        WorkoutDetails(
                            TrainingType.BIKE,
                            "Workout $id",
                            null,
                            null,
                            null,
                            ExternalData.empty().withTrainerRoad(id).withTrainerRoadActivity("new-$id"),
                        ),
                        day,
                        null,
                    )
                }
            `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
            `when`(source.getTrainerRoadReconciliationSource(day, day))
                .thenReturn(TrainerRoadReconciliationSource(workouts, emptyList()))
            val request =
                CopyFromCalendarToCalendarRequest(
                    day,
                    day,
                    listOf(TrainingType.BIKE),
                    true,
                    Platform.TRAINER_ROAD,
                    Platform.TRAINING_PEAKS,
                    trainerRoadSyncMode = mode,
                    allowStaleRemoval = true,
                )

            val result = WorkoutService(listOf(source, repository), emptyList()).copyWorkoutsC2C(request)

            assertEquals(1, result.skipped)
            assertEquals(1, result.copied)
            assertEquals("new-1", result.skippedWorkouts.single().sourceEventId)
            assertEquals(listOf("old"), result.skippedWorkouts.single().targetEventIds)
            assertTrue(
                api.workouts
                    .first()
                    .path("description")
                    .asString()
                    .contains("trainerRoadActivityId=old"),
            )
            assertEquals(1, api.creates)
        }
    }

    @Test
    fun `legacy TrainerRoad source retains the target occurrence marker on update`() {
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\ntrainerRoadId=1\ntrainerRoadActivityId=original",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Changed",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1"),
                ),
                day,
                null,
            )

        repository.updateSyncedWorkout(source, existing)

        assertTrue(
            api.workout
                .path("description")
                .asString()
                .contains("trainerRoadActivityId=original"),
        )
    }

    @Test
    fun `legacy TrainingPeaks target accepts and retains the source occurrence marker`() {
        val api =
            FakeReconciliationClient(
                reconciliationWorkout().put(
                    "description",
                    "//////////\nintervalsId=42\ntrainerRoadId=1",
                ),
            )
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Changed",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1").withTrainerRoadActivity("original"),
                ),
                day,
                null,
            )

        repository.updateSyncedWorkout(source, existing)

        assertTrue(
            api.workout
                .path("description")
                .asString()
                .contains("trainerRoadActivityId=original"),
        )
        assertTrue(
            api.workout
                .path("description")
                .asString()
                .contains("intervalsId=42"),
        )
    }

    @Test
    fun `mirror writes planned time and considers the read back time unchanged`() {
        val api = FakeReconciliationClient(reconciliationWorkout().put("startTimePlanned", "2026-11-23T09:00:00"))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val existing = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        val source =
            existing.copy(
                details = existing.details.copy(description = null, externalData = ExternalData.empty().withTrainerRoad("1")),
                startTime = LocalTime.of(7, 30),
            )
        assertTrue(repository.hasExplicitTrainerRoadId(existing))
        assertFalse(repository.isTrainerRoadWorkoutUpToDate(source, existing))

        repository.updateSyncedWorkout(source, existing)
        assertEquals("2026-11-23T07:30:00", api.workout.path("startTimePlanned").asString())
        assertTrue(api.workout.path("startTime").isNull)
        val updated = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        assertTrue(repository.isTrainerRoadWorkoutUpToDate(source, updated))
    }

    @Test
    fun `mirror preserves freshly read planned time when source has no time`() {
        val api = FakeReconciliationClient(reconciliationWorkout().put("startTimePlanned", "2026-11-23T09:00:00"))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val existing = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        val source = existing.copy(details = existing.details.copy(name = "Changed", description = null), startTime = null)
        api.workout.put("startTimePlanned", "2026-11-23T19:45:00")

        repository.updateSyncedWorkout(source, existing)

        assertEquals("2026-11-23T19:45:00", api.workout.path("startTimePlanned").asString())
        val updated = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        assertTrue(repository.isTrainerRoadWorkoutUpToDate(source, updated))
    }

    @Test
    fun `new workouts use TrainerRoad time or configured fallback`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        val workouts =
            listOf("1", "2")
                .map { id ->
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
                }.let { listOf(it[0].withStartTime(LocalTime.of(7, 30)), it[1]) }
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(source.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(workouts, emptyList()))
        val service = WorkoutService(listOf(source, repository), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.TRAINING_PEAKS,
                defaultStartTime = "18:00",
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )

        assertEquals(2, service.copyWorkoutsC2C(request).copied)
        assertEquals(
            listOf("2026-11-23T07:30:00", "2026-11-23T18:00:00"),
            api.workouts.map { it.path("startTimePlanned").asString() },
        )
        assertEquals(0, service.copyWorkoutsC2C(request).copied)
        assertEquals(2, api.creates)
    }

    @Test
    fun `mirror applies fallback once and leaves the time unchanged on replay`() {
        val api = FakeReconciliationClient(reconciliationWorkout().put("startTimePlanned", "2026-11-23T09:00:00"))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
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
                    ExternalData.empty().withTrainerRoad("1"),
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
                Platform.TRAINING_PEAKS,
                defaultStartTime = "18:00",
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )

        assertEquals(1, service.copyWorkoutsC2C(request).updated)
        assertEquals("2026-11-23T18:00:00", api.workout.path("startTimePlanned").asString())
        val replay = service.copyWorkoutsC2C(request)
        assertEquals(0, replay.updated)
        assertEquals(1, replay.alreadySynced)
        assertEquals(1, api.updates)
    }

    @Test
    fun `structured workout does not need another update after it is read back`() {
        val api = FakeReconciliationClient(reconciliationWorkout())
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val existing = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        val structure =
            WorkoutStructure(
                WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
                listOf(SingleStep("Interval", StepLength.seconds(300), StepTarget(80, 90), null, false)),
            )
        val source =
            Workout(
                existing.details.copy(
                    name = "Intervals",
                    description = null,
                    externalData = ExternalData.empty().withTrainerRoad("1"),
                ),
                existing.date,
                structure,
            )

        repository.updateSyncedWorkout(source, existing)
        val updated = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()

        assertTrue(repository.isTrainerRoadWorkoutUpToDate(source, updated))
    }

    @Test
    fun `missing source structure does not clear existing TrainingPeaks steps`() {
        val api = FakeReconciliationClient(reconciliationWorkout())
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val existing = repository.getWorkoutsForReconciliation(day, day).single()
        val structure =
            WorkoutStructure(
                WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
                listOf(SingleStep("Interval", StepLength.seconds(300), StepTarget(80, 90), null, false)),
            )
        val source =
            Workout(
                existing.details.copy(
                    name = "Intervals",
                    description = null,
                    externalData = ExternalData.empty().withTrainerRoad("1"),
                ),
                day,
                structure,
            )
        repository.updateSyncedWorkout(source, existing)
        val structured = repository.getWorkoutsForReconciliation(day, day).single()

        assertThrows(PlatformException::class.java) {
            repository.updateSyncedWorkout(source.copy(structure = null), structured)
        }
        assertEquals(1, api.updates)
        assertTrue(api.workout.path("structure").isObject)
    }

    @Test
    fun `structured TrainingPeaks target rejects mixed batches before writes`() {
        val day = LocalDate.of(2026, 11, 23)
        val structure =
            WorkoutStructure(
                WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
                listOf(SingleStep("Interval", StepLength.seconds(300), StepTarget(80, 90), null, false)),
            )
        for (origin in listOf(Platform.TRAINER_ROAD, Platform.INTERVALS)) {
            val marker = if (origin == Platform.TRAINER_ROAD) "trainerRoadId" else "intervalsId"
            val target = reconciliationWorkout().put("description", "//////////\n$marker=1")
            target.set("structure", objectMapper.readTree(ToTPStructureConverter.toStructureString(objectMapper, structure)))
            val api = FakeReconciliationClient(target)
            val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
            val sources =
                listOf("1", "2").map { id ->
                    val data =
                        if (origin == Platform.TRAINER_ROAD) {
                            ExternalData.empty().withTrainerRoad(id)
                        } else {
                            ExternalData.empty().withIntervals(id)
                        }
                    Workout(WorkoutDetails(TrainingType.BIKE, "Changed", null, null, null, data), day, null)
                }
            val source = mock(WorkoutRepository::class.java)
            `when`(source.platform()).thenReturn(origin)
            if (origin == Platform.TRAINER_ROAD) {
                `when`(source.getTrainerRoadReconciliationSource(day, day))
                    .thenReturn(TrainerRoadReconciliationSource(sources, emptyList()))
            } else {
                `when`(source.getWorkoutsForReconciliationSource(day, day, listOf(TrainingType.BIKE))).thenReturn(sources)
            }
            val service = WorkoutService(listOf(source, repository), emptyList())
            val request =
                CopyFromCalendarToCalendarRequest(
                    day,
                    day,
                    listOf(TrainingType.BIKE),
                    true,
                    origin,
                    Platform.TRAINING_PEAKS,
                    trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                    allowStaleRemoval = true,
                )

            assertThrows(PlatformException::class.java) { service.previewTrainerRoadSync(request) }
            assertThrows(PlatformException::class.java) { service.copyWorkoutsC2C(request) }
            assertEquals(0, api.creates)
            assertEquals(0, api.updates)
        }
    }

    @Test
    fun `preflight allows an unstructured target but update rechecks newly added structure`() {
        val day = LocalDate.of(2026, 11, 23)
        val api = FakeReconciliationClient(reconciliationWorkout())
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val target = repository.getWorkoutsForReconciliation(day, day).single()
        val source =
            Workout(
                target.details.copy(
                    name = "Changed",
                    description = null,
                    externalData = ExternalData.empty().withTrainerRoad("1"),
                ),
                day,
                null,
            )

        repository.validateSyncedUpdates(Platform.TRAINER_ROAD, listOf(source to target))
        val structure =
            WorkoutStructure(
                WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
                listOf(SingleStep("Interval", StepLength.seconds(300), StepTarget(80, 90), null, false)),
            )
        api.workout.set("structure", objectMapper.readTree(ToTPStructureConverter.toStructureString(objectMapper, structure)))
        assertThrows(PlatformException::class.java) { repository.updateSyncedWorkout(source, target) }
        assertEquals(0, api.updates)

        api.workout.remove("structure")
        repository.updateSyncedWorkout(source, target)
        assertEquals(1, api.updates)
    }

    @Test
    fun `new TrainerRoad workouts include the description and remain identifiable`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    "Ride steadily",
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1"),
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
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )

        assertEquals(1, service.copyWorkoutsC2C(request).copied)
        assertEquals(
            "Ride steadily\n\n//////////\ntrainerRoadId=1",
            api.workouts
                .single()
                .path("description")
                .asString(),
        )
        assertEquals(0, service.copyWorkoutsC2C(request).copied)
        assertEquals(1, api.creates)
    }

    @Test
    fun `missing structure length or intensity protects a marked workout`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val structures =
            listOf(
                """{"primaryIntensityMetric":"percentOfFtp","structure":[{"type":"step","steps":[{"targets":[{"minValue":50}]}]}]}""",
                """{"structure":[{"type":"step","steps":[{"length":{"value":300,"unit":"second"},"targets":[{"minValue":50}]}]}]}""",
            )
        for (structure in structures) {
            val workout = reconciliationWorkout()
            workout.set("structure", objectMapper.readTree(structure))
            api.workouts.clear()
            api.workouts.add(workout)
            val result = repository.getWorkoutsForReconciliation(day, day).single()
            assertEquals(null, result.structure)
            assertFalse(repository.hasExplicitTrainerRoadId(result))
        }
    }

    @Test
    fun `mirror copies changed TrainerRoad descriptions and does not repeat unchanged updates`() {
        val api = FakeReconciliationClient(reconciliationWorkout())
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    "First description",
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1"),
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
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )

        assertEquals(1, service.copyWorkoutsC2C(request).updated)
        assertEquals("First description\n\n//////////\ntrainerRoadId=1", api.workout.path("description").asString())
        assertEquals(0, service.copyWorkoutsC2C(request).updated)
        val changed = workout.copy(details = workout.details.copy(description = "Changed description"))
        `when`(source.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(listOf(changed), emptyList()))
        assertEquals(1, service.copyWorkoutsC2C(request).updated)
        assertEquals("Changed description\n\n//////////\ntrainerRoadId=1", api.workout.path("description").asString())
        assertEquals(2, api.updates)
    }

    @Test
    fun `rejects conflicting ID markers before creating a batch`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val day = LocalDate.of(2026, 11, 23)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    "Normal description",
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1"),
                ),
                day,
                null,
            )
        val conflicting =
            workout.copy(
                details =
                    workout.details.copy(
                        description = "Text containing //////////",
                        externalData = ExternalData.empty().withTrainerRoad("2"),
                    ),
            )

        assertThrows(PlatformException::class.java) {
            repository.saveTrainerRoadWorkoutsToCalendar(listOf(workout, conflicting))
        }
        assertEquals(0, api.creates)
        assertTrue(api.workouts.isEmpty())
    }

    @Test
    fun `mirror does not rewrite a 123 minute workout due to floating point rounding`() {
        val api = FakeReconciliationClient(reconciliationWorkout().put("totalTimePlanned", 2.05))
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    null,
                    Duration.ofMinutes(123),
                    null,
                    ExternalData.empty().withTrainerRoad("1"),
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
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )

        assertEquals(1, service.copyWorkoutsC2C(request).alreadySynced)
        assertEquals(1, service.copyWorkoutsC2C(request).alreadySynced)
        assertEquals(0, api.updates)
        api.workout.put("totalTimePlanned", 2.058333333333333)
        assertEquals(
            Duration.ofSeconds(7410),
            repository
                .getWorkoutsForReconciliation(day, day)
                .single()
                .details.duration,
        )
    }

    @Test
    fun `single value cadence in an unrelated workout does not block sync`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val unrelated = reconciliationWorkout().put("description", "Unrelated workout")
        unrelated.set(
            "structure",
            objectMapper.readTree(
                """{"primaryLengthMetric":"duration","primaryIntensityMetric":"percentOfFtp","structure":[
                {"type":"step","steps":[{"name":"First","length":{"value":300,"unit":"second"},
                    "targets":[{"minValue":70},{"unit":"roundOrStridePerMinute","minValue":90}]}]},
                {"type":"step","steps":[{"name":"Second","length":{"value":300,"unit":"second"},
                    "targets":[{"minValue":70},{"unit":"roundOrStridePerMinute","maxValue":95}]}]}
            ]}""",
            ),
        )
        api.workouts.add(unrelated)
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "TrainerRoad workout",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1"),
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
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )

        val steps =
            repository
                .getWorkoutsForReconciliation(day, day)
                .single()
                .structure!!
                .steps
        assertEquals(StepTarget(90, 90), (steps[0] as SingleStep).cadence)
        assertEquals(StepTarget(95, 95), (steps[1] as SingleStep).cadence)
        assertEquals(1, service.copyWorkoutsC2C(request).copied)
        assertEquals(0, service.copyWorkoutsC2C(request).copied)
        assertEquals(2, api.workouts.size)
        assertEquals("Unrelated workout", api.workouts[0].path("description").asString())
        assertEquals(1, api.creates)
    }

    @Test
    fun `unreadable structures do not block unrelated copies and protect matching workouts`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val unrelated = reconciliationWorkout().put("description", "Unrelated workout")
        val structure =
            objectMapper.readTree(
                """{"primaryLengthMetric":"duration","primaryIntensityMetric":"percentOfFtp","structure":[
                {"type":"step","steps":[{"name":"Free ride","length":{"value":300,"unit":"second"},"targets":[]}]}
            ]}""",
            )
        unrelated.set("structure", structure)
        api.workouts.add(unrelated)
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        val workout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "TrainerRoad workout",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainerRoad("1"),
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
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )

        val unrelatedRead = repository.getWorkoutsForReconciliation(day, day).single()
        assertEquals(null, unrelatedRead.structure)
        assertEquals(1, service.copyWorkoutsC2C(request).copied)
        assertEquals(
            "Unrelated workout",
            api.workouts
                .first()
                .path("description")
                .asString(),
        )

        api.workouts.removeAt(1)
        api.workouts.first().put("description", "//////////\ntrainerRoadId=1")
        val result = service.copyWorkoutsC2C(request)
        assertEquals(1, result.skipped)
        assertEquals(0, result.updated)
        assertEquals(0, result.removed)
        assertEquals(1, api.workouts.size)
        assertEquals(1, api.creates)
    }

    @Test
    fun `ambiguous TrainingPeaks markers never create duplicates or delete existing workouts`() {
        for (description in listOf(
            "//////////\ntrainerRoadId=1\ntrainerRoadId=2",
            "//////////\ntrainerRoadId=1\n//////////\ntrainerRoadId=2",
            "//////////\ntrainerRoadId=2\ntrainerRoadId=2",
        )) {
            val api = MutableCalendarClient().apply { loseFirstResponse = false }
            api.workouts.add(reconciliationWorkout().put("description", description))
            val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
            val source = mock(WorkoutRepository::class.java)
            val day = LocalDate.of(2026, 11, 23)
            val workout =
                Workout(
                    WorkoutDetails(
                        TrainingType.BIKE,
                        "Workout 2",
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
                    Platform.TRAINING_PEAKS,
                    trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
                )

            assertEquals(1, service.copyWorkoutsC2C(request).skipped)
            val mirror = request.copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)
            assertEquals(0, service.copyWorkoutsC2C(mirror).copied)
            assertEquals(0, service.copyWorkoutsC2C(mirror).removed)
            assertEquals(listOf(description), api.workouts.map { it.path("description").asString() })
            assertEquals(0, api.creates)
        }
    }

    @Test
    fun `deletes only a still planned workout with the same marked identity`() {
        val api = FakeReconciliationClient(reconciliationWorkout())
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val workout = repository.getWorkoutsForReconciliation(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)).single()
        api.workout.put("description", "//////////\ntrainerRoadId=2")

        assertThrows(PlatformException::class.java) { repository.deleteSyncedWorkout(workout) }
        assertEquals(0, api.deletes)
        api.workout.put("description", "//////////\ntrainerRoadId=1")
        repository.deleteSyncedWorkout(workout)
        assertEquals(1, api.deletes)
    }

    @Test
    fun `add missing reconciles a committed write with a lost response before retry`() {
        val api = MutableCalendarClient()
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val source = mock(WorkoutRepository::class.java)
        val day = LocalDate.of(2026, 11, 23)
        val workouts =
            listOf("1", "2").map { id ->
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
            }
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(source.getTrainerRoadReconciliationSource(day, day))
            .thenReturn(TrainerRoadReconciliationSource(workouts, emptyList()))
        val service = WorkoutService(listOf(source, repository), emptyList())
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )

        assertThrows(IllegalStateException::class.java) { service.copyWorkoutsC2C(request) }
        assertEquals(1, api.workouts.size)
        assertEquals(1, service.copyWorkoutsC2C(request).copied)
        assertEquals(0, service.copyWorkoutsC2C(request).copied)
        assertEquals(2, api.workouts.size)
        assertEquals(2, api.creates)
        assertEquals(
            setOf("//////////\ntrainerRoadId=1", "//////////\ntrainerRoadId=2"),
            api.workouts.map { it.path("description").asString() }.toSet(),
        )
    }

    @Test
    fun `overlapping manual and scheduled syncs create one workout`() {
        val api = MutableCalendarClient().apply { loseFirstResponse = false }
        val enteredCreate = CountDownLatch(1)
        val releaseCreate = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        api.beforeCreate = {
            enteredCreate.countDown()
            check(releaseCreate.await(5, TimeUnit.SECONDS))
        }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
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
                    ExternalData.empty().withTrainerRoad("1"),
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
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )
        val executor = Executors.newFixedThreadPool(2)
        try {
            val manual = executor.submit<Int> { service.copyWorkoutsC2C(request).copied }
            assertTrue(enteredCreate.await(5, TimeUnit.SECONDS))
            val scheduled =
                executor.submit<Int> {
                    secondStarted.countDown()
                    service.copyWorkoutsC2C(request).copied
                }
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS))
            releaseCreate.countDown()
            assertEquals(1, manual.get(5, TimeUnit.SECONDS))
            assertEquals(0, scheduled.get(5, TimeUnit.SECONDS))
            assertEquals(1, api.creates)
            assertEquals(1, api.workouts.size)
        } finally {
            releaseCreate.countDown()
            executor.shutdownNow()
        }
    }

    private class MutableIntervalsCalendarClient : IntervalsApiClient by mock(IntervalsApiClient::class.java) {
        val events = mutableListOf<IntervalsEventDTO>()

        override fun createEvent(
            athleteId: String,
            createEventRequestDTO: CreateEventRequestDTO,
        ): EventWriteResponseDTO {
            val id = 1001L + events.size
            events.add(
                IntervalsEventDTO(
                    id,
                    createEventRequestDTO.name,
                    createEventRequestDTO.description,
                    LocalDateTime.parse(createEventRequestDTO.start_date_local),
                    createEventRequestDTO.category,
                    createEventRequestDTO.type,
                    null,
                    null,
                    null,
                ),
            )
            return EventWriteResponseDTO(id)
        }

        override fun getEvents(
            athleteId: String,
            startDate: String,
            endDate: String,
            powerRange: Float,
            hrRange: Float,
            paceRange: Float,
        ): List<IntervalsEventDTO> = events.toList()

        override fun getEventsForReconciliation(
            athleteId: String,
            startDate: String,
            endDate: String,
        ): List<IntervalsEventIdentityDTO> =
            events.map {
                IntervalsEventIdentityDTO(it.id, it.name, it.description, it.start_date_local, it.category, it.type)
            }
    }

    private inner class MutableCalendarClient : TrainingPeaksReconciliationApiClient {
        val workouts = mutableListOf<ObjectNode>()
        var creates = 0
        var loseFirstResponse = true
        var omitEnergyOnRead = false
        var beforeCreate: () -> Unit = {}

        override fun getWorkouts(
            userId: String,
            startDate: String,
            endDate: String,
        ) = workouts.map { it.deepCopy() }

        override fun getWorkout(
            userId: String,
            workoutId: String,
        ) = workouts.single { it.path("workoutId").asString() == workoutId }.deepCopy().apply {
            if (omitEnergyOnRead) remove("energyPlanned")
        }

        override fun createWorkout(
            userId: String,
            request: CreateTPWorkoutRequestDTO,
        ): JsonNode {
            beforeCreate()
            creates++
            val saved = objectMapper.valueToTree<ObjectNode>(request)
            saved.put("workoutId", creates + 10)
            saved.put("workoutDay", request.workoutDay.atStartOfDay().toString())
            if (!saved.has("startTimePlanned")) saved.putNull("startTimePlanned")
            listOf("completed", "totalTime", "startTime", "distance", "tssActual", "calories", "powerAverage")
                .forEach { saved.putNull(it) }
            workouts.add(saved)
            if (loseFirstResponse) {
                loseFirstResponse = false
                throw IllegalStateException("response lost")
            }
            return saved.deepCopy()
        }

        override fun updateWorkout(
            userId: String,
            workoutId: String,
            request: ObjectNode,
        ): JsonNode = throw UnsupportedOperationException()

        override fun deleteWorkout(
            userId: String,
            workoutId: String,
        ): Boolean = throw UnsupportedOperationException()
    }

    private inner class FakeReconciliationClient(
        var workout: ObjectNode,
    ) : TrainingPeaksReconciliationApiClient {
        var deletes = 0
        var updates = 0
        var creates = 0

        override fun getWorkouts(
            userId: String,
            startDate: String,
            endDate: String,
        ) = listOf(workout.deepCopy())

        override fun getWorkout(
            userId: String,
            workoutId: String,
        ) = workout.deepCopy()

        override fun createWorkout(
            userId: String,
            request: CreateTPWorkoutRequestDTO,
        ): JsonNode {
            creates++
            throw UnsupportedOperationException()
        }

        override fun updateWorkout(
            userId: String,
            workoutId: String,
            request: ObjectNode,
        ): JsonNode {
            updates++
            workout = request.deepCopy()
            if (workout.path("structure").isString) {
                workout.set("structure", objectMapper.readTree(workout.path("structure").asString()))
            }
            return workout.deepCopy()
        }

        override fun deleteWorkout(
            userId: String,
            workoutId: String,
        ): Boolean {
            deletes++
            return true
        }
    }

    private fun reconciliationWorkout() =
        objectMapper.readTree(
            """{"workoutId":10,"workoutDay":"2026-11-23T00:00:00","workoutTypeValueId":2,
            "title":"Workout","description":"//////////\ntrainerRoadId=1",
            "completed":null,"totalTime":null,"startTime":null,"startTimePlanned":null,"distance":null,
            "tssActual":null,"calories":null,"powerAverage":null}""",
        ) as tools.jackson.databind.node.ObjectNode

    private fun trainingPeaksUserRepository(): TrainingPeaksUserRepository {
        val mock = mock(TrainingPeaksUserRepository::class.java)
        `when`(mock.getUser()).thenReturn(TrainingPeaksUser("123", true, false))
        return mock
    }

    private fun trainingPeaksWorkoutRepository(
        trainingPeaksApiClient: TrainingPeaksApiClient,
        library: TPWorkoutLibraryRepository = mock(TPWorkoutLibraryRepository::class.java),
        reconciliation: TrainingPeaksReconciliationApiClient = mock(TrainingPeaksReconciliationApiClient::class.java),
    ) = TrainingPeaksWorkoutRepository(
        trainingPeaksApiClient,
        mock(TrainingPeaksPlanCoachApiClient::class.java),
        TPToWorkoutConverter(),
        mock(TrainingPeaksPlanRepository::class.java),
        trainingPeaksUserRepository,
        library,
        mock(TPAttachmentService::class.java),
        mock(TrainingPeaksConfigurationRepository::class.java),
        objectMapper,
        reconciliation,
    )

    @Test
    fun `copy once accepts numeric and string response ids but rejects missing or null ids`() {
        val api =
            object : TrainingPeaksReconciliationApiClient by FakeReconciliationClient(reconciliationWorkout()) {
                var response: JsonNode = objectMapper.readTree("""{"workoutId":12}""")

                override fun createWorkout(
                    userId: String,
                    request: CreateTPWorkoutRequestDTO,
                ): JsonNode = response
            }
        val repository = trainingPeaksWorkoutRepository(mock(TrainingPeaksApiClient::class.java), reconciliation = api)
        val workout =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Workout", null, null, null, ExternalData.empty().withTrainerRoad("1")),
                LocalDate.of(2026, 11, 23),
                null,
            )

        assertEquals("12", repository.createCopyOnceWorkout(Platform.TRAINER_ROAD, workout))
        api.response = objectMapper.readTree("""{"workoutId":"12"}""")
        assertEquals("12", repository.createCopyOnceWorkout(Platform.TRAINER_ROAD, workout))
        val invalidResponses =
            listOf("""{}""", """{"workoutId":null}""", """{"workoutId":"invalid"}""", """{"workoutId":{}}""", """{"workoutId":[]}""")
        for (json in invalidResponses) {
            api.response = objectMapper.readTree(json)
            assertThrows(PlatformException::class.java) { repository.createCopyOnceWorkout(Platform.TRAINER_ROAD, workout) }
        }
    }
}
