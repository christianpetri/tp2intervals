package org.freekode.tp2intervals.infrastructure.platform.intervalsicu

import com.github.tomakehurst.wiremock.client.WireMock.*
import com.github.tomakehurst.wiremock.core.WireMockConfiguration
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import org.freekode.tp2intervals.app.workout.CopyFromCalendarToCalendarRequest
import org.freekode.tp2intervals.app.workout.SkippedSyncReason
import org.freekode.tp2intervals.app.workout.TrainerRoadSyncMode
import org.freekode.tp2intervals.app.workout.WorkoutService
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.domain.workout.structure.SingleStep
import org.freekode.tp2intervals.domain.workout.structure.StepLength
import org.freekode.tp2intervals.domain.workout.structure.StepTarget
import org.freekode.tp2intervals.domain.workout.structure.WorkoutStructure
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.configuration.DefaultConfiguration
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.CreateEventRequestDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsWorkoutRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.TrainingPeaksApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.TrainingPeaksReconciliationApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.structure.ToTPStructureConverter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.DatabindException
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.time.OffsetDateTime

@SpringBootTest
@ActiveProfiles("it")
class IntervalsApiClientIT {
    companion object {
        private const val TP_LIST_BASE = "/fitness/v7/athletes/123/workouts"

        @JvmStatic
        @RegisterExtension
        val wireMock =
            WireMockExtension
                .newInstance()
                .options(WireMockConfiguration.wireMockConfig().dynamicPort())
                .build()

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("app.intervals.api-url") { wireMock.baseUrl() }
            registry.add("app.training-peaks.api-url") { wireMock.baseUrl() }
            registry.add("app.trainer-road.api-url") { "http://127.0.0.1:9" }
            registry.add("app.default-config[intervals.api-key]") { "my-api-key" }
            registry.add("app.default-config[intervals.athlete-id]") { "i112233" }
            registry.add("app.default-config[training-peaks.auth-cookie]") { "Production_tpAuth=tp-auth-cookie" }
            registry.add("app.default-config[trainer-road.auth-cookie]") { "SharedTrainerRoadAuth=my-fav-cookie" }
        }
    }

    @Autowired
    lateinit var client: IntervalsApiClient

    @Autowired
    lateinit var workouts: IntervalsWorkoutRepository

    @Autowired
    lateinit var configuration: IntervalsConfigurationRepository

    @Autowired
    lateinit var defaults: DefaultConfiguration

    @Autowired
    lateinit var workoutService: WorkoutService

    @Autowired
    lateinit var trainingPeaksClient: TrainingPeaksApiClient

    @Autowired
    lateinit var trainingPeaksReconciliationClient: TrainingPeaksReconciliationApiClient

    @Autowired
    lateinit var jsonMapper: JsonMapper

    @Test
    fun `configured mapper preserves scheduled JSON and date offsets`() {
        val json =
            """{"types":["BIKE"],"skipSynced":true,"sourcePlatform":"INTERVALS","targetPlatform":"TRAINING_PEAKS",""" +
                """"intervalMinutes":60,"futureField":"ignored"}"""
        val request = jsonMapper.readValue(json, C2CTodayScheduledRequest::class.java)
        assertEquals(60, request.intervalMinutes)
        assertFalse(jsonMapper.readTree(jsonMapper.writeValueAsString(request)).has("defaultStartTime"))
        assertThrows(DatabindException::class.java) {
            jsonMapper.readValue(json.replace(":60,", ":3.5,"), C2CTodayScheduledRequest::class.java)
        }
        val offset = OffsetDateTime.parse("2026-12-10T18:00:00+02:00")
        assertEquals(offset, jsonMapper.readValue("\"$offset\"", OffsetDateTime::class.java))
        val structure =
            WorkoutStructure(
                WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
                listOf(SingleStep(null, StepLength.seconds(300), StepTarget(50, 50), null, false)),
            )
        val structureJson = jsonMapper.readTree(ToTPStructureConverter.toStructureString(jsonMapper, structure))
        assertFalse(structureJson.has("visualizationDistanceUnit"))
        assertFalse(structureJson["structure"][0]["steps"][0].has("name"))
    }

    @Test
    fun `both TrainingPeaks clients read structured workouts through the v7 list endpoint`() {
        val path = "$TP_LIST_BASE/2026-11-23/2026-11-23"
        val response =
            """
            [{
              "workoutId": 1001,
              "workoutDay": "2026-11-23T00:00:00",
              "workoutTypeValueId": 2,
              "title": "Workout",
              "description": "Planned",
              "unknownFutureField": "ignored",
              "totalTimePlanned": 0.25,
              "tssPlanned": 25,
              "coachComments": "Comment",
              "structure": {
                "structure": [],
                "primaryLengthMetric": "duration",
                "primaryIntensityMetric": "percentOfFtp",
                "visualizationDistanceUnit": "meter"
              }
            }]
            """.trimIndent()
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(get(urlEqualTo(path)).willReturn(okJson(response)))

        val typed = trainingPeaksClient.getWorkouts("123", "2026-11-23", "2026-11-23").single()
        val raw = trainingPeaksReconciliationClient.getWorkouts("123", "2026-11-23", "2026-11-23").single()

        assertEquals("1001", typed.id)
        assertEquals("Planned", typed.description)
        assertEquals("percentOfFtp", typed.structure?.primaryIntensityMetric)
        assertEquals("1001", raw["workoutId"].asString())
        assertEquals("Comment", raw["coachComments"].asString())
        assertEquals("percentOfFtp", raw["structure"]["primaryIntensityMetric"].asString())
        wireMock.verify(2, getRequestedFor(urlEqualTo(path)))
    }

    @Test
    fun `test configuration overrides provider credentials from the environment`() {
        assertEquals("my-api-key", configuration.getConfiguration().apiKey)
        assertEquals("i112233", configuration.getConfiguration().athleteId)
        assertEquals("Production_tpAuth=tp-auth-cookie", defaults.defaultConfig?.get("training-peaks.auth-cookie"))
        assertEquals("SharedTrainerRoadAuth=my-fav-cookie", defaults.defaultConfig?.get("trainer-road.auth-cookie"))
    }

    @Test
    fun `update sends PUT and decodes event id, while 404 is not a successful update`() {
        val path = "/api/v1/athlete/i112233/events/42"
        wireMock.stubFor(put(urlEqualTo(path)).willReturn(okJson("""{"id":42,"name":"Workout","category":"WORKOUT"}""")))
        val request = CreateEventRequestDTO("2026-11-23T18:00:00", "Workout", "Ride", "WORKOUT", "description")

        assertEquals(42L, client.updateEvent("i112233", "42", request)?.id)
        wireMock.verify(putRequestedFor(urlEqualTo(path)).withRequestBody(matchingJsonPath("$.name", equalTo("Workout"))))

        wireMock.stubFor(put(urlEqualTo("/api/v1/athlete/i112233/events/43")).willReturn(notFound()))
        assertNull(client.updateEvent("i112233", "43", request))
    }

    @Test
    fun `event lookup distinguishes found not found and provider failures`() {
        val path = "/api/v1/athlete/i112233/events"
        wireMock.stubFor(
            get(urlEqualTo("$path/42")).willReturn(
                okJson(
                    """{"id":42,"name":"Workout","description":null,"start_date_local":"2026-12-10T18:00:00","category":"WORKOUT","type":"Ride"}""",
                ),
            ),
        )
        wireMock.stubFor(get(urlEqualTo("$path/43")).willReturn(notFound()))
        wireMock.stubFor(get(urlEqualTo("$path/44")).willReturn(serverError().withBody("private provider details")))
        assertEquals(LocalDate.of(2026, 12, 10), workouts.getWorkoutLocation("42"))
        assertNull(workouts.getWorkoutLocation("43"))
        val error = assertThrows(PlatformException::class.java) { workouts.getWorkoutLocation("44") }
        assertEquals(Platform.INTERVALS, error.platform)
        assertEquals("HTTP request failed with status 500", error.message)
    }

    @Test
    fun `move note creation and update use note category and a partial update`() {
        val collection = "/api/v1/athlete/i112233/events"
        val path = "$collection/301"
        wireMock.stubFor(post(urlEqualTo(collection)).willReturn(okJson("""{"id":301}""")))
        wireMock.stubFor(
            get(urlEqualTo(path)).willReturn(
                okJson(
                    """{"id":301,"name":"Copy once: source date changed","description":"Old","start_date_local":"2026-12-10T00:00:00","category":"NOTE","type":null,"external_id":"tp2i-note:v1:tp:10:42"}""",
                ),
            ),
        )
        wireMock.stubFor(put(urlEqualTo(path)).willReturn(okJson("""{"id":301}""")))
        val date = LocalDate.of(2026, 12, 10)
        assertEquals("301", workouts.createCopyOnceNote(date, "Copy once: source date changed", "Old", "tp2i-note:v1:tp:10:42"))
        assertEquals(date, workouts.getCopyOnceNote("301")?.date)
        workouts.updateCopyOnceNote("301", date.plusDays(1), "New")
        wireMock.verify(
            postRequestedFor(urlEqualTo(collection))
                .withRequestBody(matchingJsonPath("$.category", equalTo("NOTE")))
                .withRequestBody(matchingJsonPath("$.external_id", equalTo("tp2i-note:v1:tp:10:42"))),
        )
        wireMock.verify(
            putRequestedFor(urlEqualTo(path))
                .withRequestBody(equalToJson("""{"start_date_local":"2026-12-11T00:00:00","description":"New"}""")),
        )
    }

    @Test
    fun `athlete timezone must be present and valid`() {
        val path = "/api/v1/athlete/i112233"
        wireMock.stubFor(get(urlEqualTo(path)).willReturn(okJson("""{"id":"i112233","timezone":"Europe/Amsterdam"}""")))
        assertEquals("Europe/Amsterdam", configuration.calendarTimeZone().id)
        wireMock.stubFor(get(urlEqualTo(path)).atPriority(1).willReturn(okJson("""{"id":"i112233"}""")))
        assertThrows(PlatformException::class.java) { configuration.calendarTimeZone() }
    }

    @Test
    fun `copy once updates only the source description and verifies it`() {
        val collection = "/api/v1/athlete/i112233/events"
        val marker = CopyOnceMarker(Platform.INTERVALS, "42", Platform.TRAINING_PEAKS, "123", "99")
        val before =
            """
            [{
              "id": 42,
              "name": "Workout",
              "description": "Original",
              "start_date_local": "2026-11-23T18:00:00",
              "category": "WORKOUT",
              "type": "Ride",
              "external_id": "foreign-key"
            }]
            """.trimIndent()
        val after =
            """
            [{
              "id": 42,
              "name": "Workout",
              "description": "Original\n$marker",
              "start_date_local": "2026-11-23T18:00:00",
              "category": "WORKOUT",
              "type": "Ride",
              "external_id": "foreign-key"
            }]
            """.trimIndent()
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("source-note")
                .whenScenarioStateIs("Started")
                .willReturn(okJson(before)),
        )
        wireMock.stubFor(
            put(urlEqualTo("$collection/42"))
                .inScenario("source-note")
                .whenScenarioStateIs("Started")
                .willSetStateTo("Updated")
                .willReturn(okJson("""{"id":42}""")),
        )
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("source-note")
                .whenScenarioStateIs("Updated")
                .willReturn(okJson(after)),
        )
        val source =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Workout", "Original", null, null, ExternalData.empty().withIntervals("42")),
                LocalDate.of(2026, 11, 23),
                null,
                intervalsExternalId = "foreign-key",
            )

        workouts.appendCopyOnceMarker(source, marker)

        wireMock.verify(
            putRequestedFor(urlEqualTo("$collection/42"))
                .withRequestBody(equalToJson("""{"description":"Original\n$marker"}""")),
        )
    }

    @Test
    fun `copy once to Intervals keeps TrainingPeaks source read only without marker permission`() {
        val collection = "/api/v1/athlete/i112233/events"
        val tpBase = "/fitness/v6/athletes/123/workouts"
        val original =
            """
            {
              "workoutId": 1001,
              "workoutDay": "2026-11-23T00:00:00",
              "workoutTypeValueId": 2,
              "title": "Workout",
              "description": "Original",
              "completed": null,
              "totalTime": null,
              "startTime": null,
              "startTimePlanned": null,
              "distance": null,
              "tssActual": null,
              "calories": null,
              "powerAverage": null
            }
            """.trimIndent()
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/user"))
                .willReturn(okJson("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":false}}""")),
        )
        wireMock.stubFor(get(urlEqualTo("$TP_LIST_BASE/2026-11-23/2026-11-23")).willReturn(okJson("[$original]")))
        wireMock.stubFor(get(urlEqualTo("$tpBase/1001")).willReturn(okJson(original)))
        val copiedEvent =
            """
            [{
              "id": 8101,
              "name": "Workout",
              "description": "Original",
              "start_date_local": "2026-11-23T00:00:00",
              "category": "WORKOUT",
              "type": "Ride",
              "external_id": "tp2i:v1:tp:1001"
            }]
            """.trimIndent()
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("copy-once-external-id")
                .whenScenarioStateIs("Started")
                .willReturn(okJson("[]")),
        )
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("copy-once-external-id")
                .whenScenarioStateIs("Created")
                .willReturn(okJson(copiedEvent)),
        )
        wireMock.stubFor(
            post(urlEqualTo(collection))
                .inScenario("copy-once-external-id")
                .whenScenarioStateIs("Started")
                .willSetStateTo("Created")
                .willReturn(okJson("""{"id":8101}""")),
        )
        val day = LocalDate.of(2026, 11, 23)
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            )
        val preview = workoutService.previewTrainerRoadSync(request)
        assertEquals(1, preview.copied)
        workoutService.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))
        val matched = workoutService.previewTrainerRoadSync(request)
        assertEquals(0, matched.copied)
        assertEquals(1, matched.alreadySynced)
        assertEquals("1001", matched.matchedWorkouts.single().sourceId)
        assertEquals("8101", matched.matchedWorkouts.single().intervalsId)
        wireMock.verify(1, postRequestedFor(urlEqualTo(collection)))
        wireMock.verify(
            postRequestedFor(urlEqualTo(collection))
                .withRequestBody(matchingJsonPath("$.external_id", equalTo("tp2i:v1:tp:1001"))),
        )
        wireMock.verify(0, putRequestedFor(urlEqualTo("$tpBase/1001")))
        wireMock.verify(getRequestedFor(urlEqualTo("$TP_LIST_BASE/2026-11-23/2026-11-23")))
        wireMock.verify(
            getRequestedFor(urlPathEqualTo(collection))
                .withQueryParam("oldest", equalTo("2026-08-25"))
                .withQueryParam("newest", equalTo("2027-02-21"))
                .withQueryParam("category", equalTo("WORKOUT")),
        )
    }

    @Test
    fun `repeated copy once runs do not duplicate an edited moved workout with rounded duration`() {
        val collection = "/api/v1/athlete/i112233/events"
        val tpBase = "/fitness/v6/athletes/123/workouts"
        val original =
            """
            {
              "workoutId": 945678,
              "workoutDay": "2026-11-23T00:00:00",
              "workoutTypeValueId": 2,
              "title": "Workout",
              "description": "Original",
              "totalTimePlanned": 1.9861111111,
              "completed": null,
              "totalTime": null,
              "startTime": null,
              "startTimePlanned": null,
              "distance": null,
              "tssActual": null,
              "calories": null,
              "powerAverage": null
            }
            """.trimIndent()
        val editedEvent =
            """
            [{
              "id": 945679,
              "name": "Workout",
              "description": "User edited this description",
              "start_date_local": "2026-11-24T00:00:00",
              "category": "WORKOUT",
              "type": "Ride",
              "moving_time": 7140,
              "external_id": "tp2i:v1:tp:945678"
            }]
            """.trimIndent()
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/user"))
                .willReturn(okJson("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":false}}""")),
        )
        wireMock.stubFor(get(urlEqualTo("$TP_LIST_BASE/2026-11-23/2026-11-23")).willReturn(okJson("[$original]")))
        wireMock.stubFor(get(urlEqualTo("$tpBase/945678")).willReturn(okJson(original)))
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("repeated-copy")
                .whenScenarioStateIs("Started")
                .willReturn(okJson("[]")),
        )
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("repeated-copy")
                .whenScenarioStateIs("Created")
                .willReturn(okJson(editedEvent)),
        )
        wireMock.stubFor(
            post(urlEqualTo(collection))
                .inScenario("repeated-copy")
                .whenScenarioStateIs("Started")
                .willSetStateTo("Created")
                .willReturn(okJson("""{"id":945679}""")),
        )
        val day = LocalDate.of(2026, 11, 23)
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            )

        val firstPreview = workoutService.previewTrainerRoadSync(request)
        assertEquals(1, firstPreview.copied)
        workoutService.copyWorkoutsC2C(request.copy(expectedActions = firstPreview.previewActions))

        repeat(25) {
            val preview = workoutService.previewTrainerRoadSync(request)
            assertEquals(0, preview.copied)
            assertEquals(1, preview.alreadySynced)
            assertEquals(day.plusDays(1), preview.matchedWorkouts.single().targetDate)
            workoutService.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))
        }

        wireMock.verify(1, postRequestedFor(urlEqualTo(collection)))
        wireMock.verify(
            postRequestedFor(urlEqualTo(collection))
                .withRequestBody(matchingJsonPath("$.external_id", equalTo("tp2i:v1:tp:945678"))),
        )
        wireMock.verify(0, putRequestedFor(urlEqualTo("$collection/945679")))
        wireMock.verify(0, putRequestedFor(urlEqualTo("$tpBase/945678")))
    }

    @Test
    fun `copy once reviews a legacy description marker without creating another event`() {
        val collection = "/api/v1/athlete/i112233/events"
        val tpBase = "/fitness/v6/athletes/123/workouts"
        val original =
            """
            {
              "workoutId": 945680,
              "workoutDay": "2026-11-23T00:00:00",
              "workoutTypeValueId": 2,
              "title": "Workout",
              "description": "Original",
              "completed": null,
              "totalTime": null,
              "startTime": null,
              "startTimePlanned": null,
              "distance": null,
              "tssActual": null,
              "calories": null,
              "powerAverage": null
            }
            """.trimIndent()
        val legacyEvent =
            """
            {
              "id": 945681,
              "name": "Workout",
              "description": "Original\n//////////\ntrainingPeaksId=945680",
              "start_date_local": "2026-11-23T00:00:00",
              "category": "WORKOUT",
              "type": "Ride",
              "external_id": null
            }
            """.trimIndent()
        val newEvent =
            """
            {
              "id": 945682,
              "name": "Workout",
              "description": "Original",
              "start_date_local": "2026-11-23T00:00:00",
              "category": "WORKOUT",
              "type": "Ride",
              "external_id": "tp2i:v1:tp:945680"
            }
            """.trimIndent()
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/user"))
                .willReturn(okJson("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":false}}""")),
        )
        wireMock.stubFor(get(urlEqualTo("$TP_LIST_BASE/2026-11-23/2026-11-23")).willReturn(okJson("[$original]")))
        wireMock.stubFor(get(urlEqualTo("$tpBase/945680")).willReturn(okJson(original)))
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("legacy-copy")
                .whenScenarioStateIs("Started")
                .willReturn(okJson("[$legacyEvent]")),
        )
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("legacy-copy")
                .whenScenarioStateIs("Created")
                .willReturn(okJson("[$legacyEvent,$newEvent]")),
        )
        wireMock.stubFor(
            post(urlEqualTo(collection))
                .inScenario("legacy-copy")
                .whenScenarioStateIs("Started")
                .willSetStateTo("Created")
                .willReturn(okJson("""{"id":945682}""")),
        )
        val day = LocalDate.of(2026, 11, 23)
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            )

        val preview = workoutService.previewTrainerRoadSync(request)
        assertEquals(0, preview.copied)
        assertEquals(0, preview.alreadySynced)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
        workoutService.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))
        wireMock.verify(0, postRequestedFor(urlEqualTo(collection)))
        wireMock.verify(0, putRequestedFor(urlEqualTo("$collection/945681")))
    }

    @Test
    fun `copy once does not duplicate a confirmed event omitted by the event list`() {
        val collection = "/api/v1/athlete/i112233/events"
        val tpBase = "/fitness/v6/athletes/123/workouts"
        val original =
            """
            {
              "workoutId": 945690,
              "workoutDay": "2026-11-23T00:00:00",
              "workoutTypeValueId": 2,
              "title": "Workout",
              "description": "Original",
              "completed": null,
              "totalTime": null,
              "startTime": null,
              "startTimePlanned": null,
              "distance": null,
              "tssActual": null,
              "calories": null,
              "powerAverage": null
            }
            """.trimIndent()
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/user"))
                .willReturn(okJson("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":false}}""")),
        )
        wireMock.stubFor(get(urlEqualTo("$TP_LIST_BASE/2026-11-23/2026-11-23")).willReturn(okJson("[$original]")))
        wireMock.stubFor(get(urlEqualTo("$tpBase/945690")).willReturn(okJson(original)))
        wireMock.stubFor(get(urlPathEqualTo(collection)).willReturn(okJson("[]")))
        wireMock.stubFor(
            post(urlEqualTo(collection))
                .inScenario("invisible-copy")
                .whenScenarioStateIs("Started")
                .willSetStateTo("Created")
                .willReturn(okJson("""{"id":945691}""")),
        )
        wireMock.stubFor(
            post(urlEqualTo(collection))
                .inScenario("invisible-copy")
                .whenScenarioStateIs("Created")
                .willReturn(okJson("""{"id":945692}""")),
        )
        val day = LocalDate.of(2026, 11, 23)
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            )

        val initial = workoutService.previewTrainerRoadSync(request)
        assertEquals(1, initial.copied)
        workoutService.copyWorkoutsC2C(request.copy(expectedActions = initial.previewActions))
        val afterOmission = workoutService.previewTrainerRoadSync(request)
        assertEquals(0, afterOmission.copied)
        assertEquals(1, afterOmission.skipped)
        workoutService.copyWorkoutsC2C(request.copy(expectedActions = afterOmission.previewActions))

        wireMock.verify(
            1,
            postRequestedFor(urlEqualTo(collection))
                .withRequestBody(matchingJsonPath("$.external_id", equalTo("tp2i:v1:tp:945690"))),
        )
    }

    @Test
    fun `copy once rejects failed Intervals event list responses without creating workouts`() {
        val collection = "/api/v1/athlete/i112233/events"
        val original =
            """
            {
              "workoutId": 945693,
              "workoutDay": "2026-11-23T00:00:00",
              "workoutTypeValueId": 2,
              "title": "Workout",
              "description": "Original",
              "completed": null,
              "totalTime": null,
              "startTime": null,
              "startTimePlanned": null,
              "distance": null,
              "tssActual": null,
              "calories": null,
              "powerAverage": null
            }
            """.trimIndent()
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/user"))
                .willReturn(okJson("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":false}}""")),
        )
        wireMock.stubFor(get(urlEqualTo("$TP_LIST_BASE/2026-11-23/2026-11-23")).willReturn(okJson("[$original]")))
        val day = LocalDate.of(2026, 11, 23)
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            )

        for (status in listOf(429, 500)) {
            wireMock.stubFor(get(urlPathEqualTo(collection)).atPriority(1).willReturn(aResponse().withStatus(status)))
            assertThrows(PlatformException::class.java, { workoutService.previewTrainerRoadSync(request) }, "HTTP $status")
            wireMock.verify(0, postRequestedFor(urlEqualTo(collection)))
        }
        wireMock.stubFor(get(urlPathEqualTo(collection)).atPriority(1).willReturn(notFound()))
        assertThrows(RuntimeException::class.java) { workoutService.previewTrainerRoadSync(request) }
        wireMock.verify(0, postRequestedFor(urlEqualTo(collection)))
    }

    @Test
    fun `copy once from Intervals keeps Intervals source read only without marker permission`() {
        val collection = "/api/v1/athlete/i112233/events"
        val tpBase = "/fitness/v6/athletes/123/workouts"
        val event =
            """
            [{
              "id": 2002,
              "name": "Workout",
              "description": "Original",
              "start_date_local": "2026-11-23T18:00:00",
              "category": "WORKOUT",
              "type": "Ride",
              "external_id": "foreign-key",
              "workout_doc": null,
              "moving_time": null,
              "icu_training_load": null
            }]
            """.trimIndent()
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/user"))
                .willReturn(okJson("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":false}}""")),
        )
        wireMock.stubFor(get(urlEqualTo("$TP_LIST_BASE/2026-11-09/2026-12-07")).willReturn(okJson("[]")))
        wireMock.stubFor(get(urlPathEqualTo(collection)).willReturn(okJson(event)))
        wireMock.stubFor(get(urlEqualTo("$collection/2002")).willReturn(okJson(event.removePrefix("[").removeSuffix("]"))))
        wireMock.stubFor(post(urlEqualTo(tpBase)).willReturn(okJson("""{"workoutId":8202}""")))
        val day = LocalDate.of(2026, 11, 23)
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.INTERVALS,
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            )
        val preview = workoutService.previewTrainerRoadSync(request)
        assertEquals(1, preview.copied)
        workoutService.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))
        val missing = workoutService.previewTrainerRoadSync(request)
        assertEquals(0, missing.copied)
        assertEquals(
            org.freekode.tp2intervals.app.workout.SkippedSyncReason.COPY_ONCE_MISSING,
            missing.skippedWorkouts.single().reason,
        )
        wireMock.verify(1, postRequestedFor(urlEqualTo(tpBase)))
        wireMock.verify(0, putRequestedFor(urlEqualTo("$collection/2002")))
        wireMock.verify(getRequestedFor(urlEqualTo("$TP_LIST_BASE/2026-11-09/2026-12-07")))
        wireMock.verify(
            getRequestedFor(urlPathEqualTo(collection))
                .withQueryParam("oldest", equalTo("2026-11-23"))
                .withQueryParam("newest", equalTo("2026-11-23")),
        )
    }

    @Test
    fun `copy once does not trust a source marker when the external ID is absent remotely`() {
        val collection = "/api/v1/athlete/i112233/events"
        val tpBase = "/fitness/v6/athletes/123/workouts"
        val tpDate = "$TP_LIST_BASE/2026-11-23/2026-11-23"
        val marker = "tp2i-copy-once:v1:TRAINING_PEAKS:10:INTERVALS:i112233:42"

        fun tp(description: String) =
            """{"workoutId":10,"workoutDay":"2026-11-23T00:00:00","workoutTypeValueId":2,"title":"Workout","description":"$description","completed":null,"totalTime":null,"startTime":null,"startTimePlanned":null,"distance":null,"tssActual":null,"calories":null,"powerAverage":null}"""
        val original = tp("Original")
        val recorded = tp("Original\\n$marker")
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/user"))
                .willReturn(okJson("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":false}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo(tpDate))
                .inScenario("copy-once")
                .whenScenarioStateIs("Started")
                .willReturn(okJson("[$original]")),
        )
        wireMock.stubFor(
            get(urlEqualTo(tpDate))
                .inScenario("copy-once")
                .whenScenarioStateIs("Recorded")
                .willReturn(okJson("[$recorded]")),
        )
        wireMock.stubFor(
            get(urlEqualTo("$tpBase/10"))
                .inScenario("copy-once")
                .whenScenarioStateIs("Started")
                .willReturn(okJson(original)),
        )
        wireMock.stubFor(
            get(urlEqualTo("$tpBase/10"))
                .inScenario("copy-once")
                .whenScenarioStateIs("Created")
                .willReturn(okJson(original)),
        )
        wireMock.stubFor(
            get(urlEqualTo("$tpBase/10"))
                .inScenario("copy-once")
                .whenScenarioStateIs("Recorded")
                .willReturn(okJson(recorded)),
        )
        wireMock.stubFor(get(urlPathEqualTo(collection)).willReturn(okJson("[]")))
        wireMock.stubFor(
            post(urlEqualTo(collection))
                .inScenario("copy-once")
                .whenScenarioStateIs("Started")
                .willSetStateTo("Created")
                .willReturn(okJson("""{"id":42}""")),
        )
        wireMock.stubFor(
            put(urlEqualTo("$tpBase/10"))
                .inScenario("copy-once")
                .whenScenarioStateIs("Created")
                .willSetStateTo("Recorded")
                .willReturn(okJson(recorded)),
        )
        val day = LocalDate.of(2026, 11, 23)
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            )

        val preview = workoutService.previewTrainerRoadSync(request)
        assertEquals(1, preview.copied)
        workoutService.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, allowCopyOnceSourceWrite = true))
        val afterDeletion = workoutService.previewTrainerRoadSync(request)

        assertEquals(0, afterDeletion.copied)
        assertEquals(1, afterDeletion.skipped)
        wireMock.verify(1, postRequestedFor(urlEqualTo(collection)))
        wireMock.verify(
            postRequestedFor(urlEqualTo(collection))
                .withRequestBody(matchingJsonPath("$.external_id", equalTo("tp2i:v1:tp:10"))),
        )
        wireMock.verify(
            putRequestedFor(urlEqualTo("$tpBase/10"))
                .withRequestBody(matchingJsonPath("$.description", equalTo("Original\n$marker"))),
        )
    }

    @Test
    fun `copy once through real clients preserves a deleted TrainingPeaks destination as missing`() {
        val collection = "/api/v1/athlete/i112233/events"
        val tpBase = "/fitness/v6/athletes/123/workouts"
        val marker = "tp2i-copy-once:v1:INTERVALS:42:TRAINING_PEAKS:123:99"

        fun event(description: String) =
            """[{"id":42,"name":"Workout","description":"$description","start_date_local":"2026-11-23T18:00:00","category":"WORKOUT","type":"Ride","external_id":"foreign-key","workout_doc":null,"moving_time":null,"icu_training_load":null}]"""
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/token"))
                .willReturn(okJson("""{"token":{"access_token":"test-token"}}""")),
        )
        wireMock.stubFor(
            get(urlEqualTo("/users/v3/user"))
                .willReturn(okJson("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":false}}""")),
        )
        wireMock.stubFor(get(urlEqualTo("$TP_LIST_BASE/2026-11-09/2026-12-07")).willReturn(okJson("[]")))
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("reverse-copy-once")
                .whenScenarioStateIs("Started")
                .willReturn(okJson(event("Original"))),
        )
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("reverse-copy-once")
                .whenScenarioStateIs("Created")
                .willReturn(okJson(event("Original"))),
        )
        wireMock.stubFor(
            get(urlPathEqualTo(collection))
                .inScenario("reverse-copy-once")
                .whenScenarioStateIs("Recorded")
                .willReturn(okJson(event("Original\\n$marker"))),
        )
        wireMock.stubFor(
            get(urlEqualTo("$collection/42"))
                .inScenario("reverse-copy-once")
                .whenScenarioStateIs("Started")
                .willReturn(okJson(event("Original").removePrefix("[").removeSuffix("]"))),
        )
        wireMock.stubFor(
            post(urlEqualTo(tpBase))
                .inScenario("reverse-copy-once")
                .whenScenarioStateIs("Started")
                .willSetStateTo("Created")
                .willReturn(okJson("""{"workoutId":99}""")),
        )
        wireMock.stubFor(
            put(urlEqualTo("$collection/42"))
                .inScenario("reverse-copy-once")
                .whenScenarioStateIs("Created")
                .willSetStateTo("Recorded")
                .willReturn(okJson("""{"id":42}""")),
        )
        val day = LocalDate.of(2026, 11, 23)
        val request =
            CopyFromCalendarToCalendarRequest(
                day,
                day,
                listOf(TrainingType.BIKE),
                true,
                Platform.INTERVALS,
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            )

        val preview = workoutService.previewTrainerRoadSync(request)
        assertEquals(1, preview.copied)
        workoutService.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, allowCopyOnceSourceWrite = true))
        val afterDeletion = workoutService.previewTrainerRoadSync(request)

        assertEquals(0, afterDeletion.copied)
        assertEquals(
            org.freekode.tp2intervals.app.workout.SkippedSyncReason.COPY_ONCE_MISSING,
            afterDeletion.skippedWorkouts.single().reason,
        )
        wireMock.verify(1, postRequestedFor(urlEqualTo(tpBase)))
        wireMock.verify(
            putRequestedFor(urlEqualTo("$collection/42"))
                .withRequestBody(equalToJson("""{"description":"Original\n$marker"}""")),
        )
    }

    @Test
    fun `mirror recognizes an existing event by description without local tracking`() {
        val collection = "/api/v1/athlete/i112233/events"
        val event = "$collection/142"
        wireMock.stubFor(post(urlEqualTo(collection)).willReturn(okJson("""{"id":142}""")))
        wireMock.stubFor(delete(urlEqualTo(event)).willReturn(ok()))
        val source =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Workout", null, null, null, ExternalData.empty().withTrainerRoad("123")),
                LocalDate.of(2026, 11, 23),
                null,
            )
        val target =
            source.copy(
                details =
                    source.details.copy(
                        description = source.details.externalData.toSimpleString(),
                        externalData = source.details.externalData.withIntervals("142"),
                    ),
            )

        workouts.saveTrainerRoadWorkoutsToCalendar(listOf(source))

        wireMock.verify(
            postRequestedFor(urlEqualTo(collection))
                .withRequestBody(matchingJsonPath("$.start_date_local", equalTo("2026-11-23T00:00:00"))),
        )
        wireMock.stubFor(
            get(urlPathEqualTo(collection)).willReturn(
                okJson(
                    """[{"id":142,"name":"Edited","description":"//////////\ntrainerRoadId=123","start_date_local":"2026-11-23T18:00:00","category":"WORKOUT","type":"Ride"}]""",
                ),
            ),
        )
        val origin = mock(WorkoutRepository::class.java)
        val date = requireNotNull(source.date)
        `when`(origin.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(origin.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(source))
        `when`(origin.getTrainerRoadReconciliationSource(date, date))
            .thenReturn(
                org.freekode.tp2intervals.domain.workout
                    .TrainerRoadReconciliationSource(listOf(source), emptyList()),
            )
        val service = WorkoutService(listOf(origin, workouts), emptyList())
        val preview =
            service.previewTrainerRoadSync(
                CopyFromCalendarToCalendarRequest(
                    date,
                    date,
                    listOf(TrainingType.BIKE),
                    true,
                    Platform.TRAINER_ROAD,
                    Platform.INTERVALS,
                    trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                    allowStaleRemoval = true,
                ),
            )
        assertEquals(0, preview.copied)
        assertEquals(1, preview.updated)
        assertEquals(0, preview.skipped)

        workouts.deleteSyncedWorkout(target)

        wireMock.verify(deleteRequestedFor(urlEqualTo(event)))
    }
}
