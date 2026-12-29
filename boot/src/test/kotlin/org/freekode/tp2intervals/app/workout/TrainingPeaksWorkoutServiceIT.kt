package org.freekode.tp2intervals.app.workout

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching
import config.BaseSpringITConfig
import config.mock.ProviderHttpStubs
import org.freekode.tp2intervals.app.plan.CopyLibraryRequest
import org.freekode.tp2intervals.app.plan.DeleteLibraryRequest
import org.freekode.tp2intervals.app.plan.LibraryService
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.structure.StepModifier
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters

class TrainingPeaksWorkoutServiceIT : BaseSpringITConfig() {
    @Autowired
    lateinit var libraryService: LibraryService

    @Autowired
    lateinit var workoutService: WorkoutService

    private val platform = Platform.TRAINING_PEAKS
    private val trainingPeaks = "/training-peaks"
    private val tpWorkouts = "$trainingPeaks/fitness/v6/athletes/123/workouts"

    @BeforeEach
    fun stubProviders() {
        ProviderHttpStubs.intervalsFolders(wireMockServer)
        wireMockServer.stubFor(
            get(urlPathEqualTo("$trainingPeaks/users/v3/token"))
                .willReturn(json("""{"token":{"access_token":"synthetic-token"}}"""))
        )
        wireMockServer.stubFor(
            get(urlPathEqualTo("$trainingPeaks/users/v3/user"))
                .willReturn(json("""{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":true}}"""))
        )
        wireMockServer.stubFor(
            get(urlPathMatching("$trainingPeaks/fitness/v1/athletes/123/calendarNote/[^/]+/[^/]+"))
                .willReturn(json("[]"))
        )
    }

    @Test
    fun `should sync planned workouts`() {
        val intervalsEvents = (1..5).joinToString(",", "[", "]") { id ->
            """{"id":$id,"name":"Synthetic ride $id","start_date_local":"2024-03-11T00:00:00","category":"WORKOUT","type":"Ride"}"""
        }
        wireMockServer.stubFor(
            get(urlPathEqualTo("/intervals/api/v1/athlete/i112233/events")).willReturn(json(intervalsEvents))
        )
        stubCalendarWorkouts(0, LocalDate.parse("2024-03-11"))
        wireMockServer.stubFor(post(urlPathEqualTo(tpWorkouts)).willReturn(aResponse().withStatus(200)))

        val startDate = LocalDate.parse("2024-03-11")
        val endDate = LocalDate.parse("2024-03-17")
        val copyRequest = CopyFromCalendarToCalendarRequest(
            startDate, endDate,
            TrainingType.DEFAULT_LIST,
            true,
            Platform.INTERVALS,
            platform
        )
        val response = workoutService.copyWorkoutsC2C(copyRequest)

        Assertions.assertEquals(response.copied, 5)
        wireMockServer.verify(5, postRequestedFor(urlPathEqualTo(tpWorkouts)))
        wireMockServer.verify(
            1,
            postRequestedFor(urlPathEqualTo(tpWorkouts))
                .withRequestBody(matchingJsonPath("$.title", equalTo("Synthetic ride 1")))
                .withRequestBody(matchingJsonPath("$.workoutDay", equalTo("2024-03-11")))
        )
    }

    @Test
    fun `should copy plan`() {
        val appliedDate = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusDays(365)
        ProviderHttpStubs.intervalsFolders(wireMockServer, appliedDate.minusDays(365).toString())
        wireMockServer.stubFor(
            get(urlPathEqualTo("$trainingPeaks/plans/v1/plans"))
                .willReturn(json("""[{"planId":"plan-1","title":"Synthetic plan","workoutCount":23}]"""))
        )
        wireMockServer.stubFor(
            get(urlPathEqualTo("$trainingPeaks/exerciselibrary/v2/libraries")).willReturn(json("[]"))
        )
        wireMockServer.stubFor(
            post(urlPathEqualTo("$trainingPeaks/plans/v1/commands/applyplan"))
                .willReturn(json("""[{"appliedPlanId":"applied-1","startDate":"${appliedDate}T00:00:00","endDate":"${appliedDate.plusDays(6)}T00:00:00"}]"""))
        )
        wireMockServer.stubFor(
            post(urlPathEqualTo("$trainingPeaks/plans/v1/commands/removeplan"))
                .willReturn(aResponse().withStatus(200))
        )
        stubCalendarWorkouts(23, appliedDate)

        val plan = libraryService.findByPlatform(platform)
            .find { it.name == "Synthetic plan" }
        val response = libraryService.copyLibrary(
            CopyLibraryRequest(
                plan!!,
                "${plan.name} ${LocalDateTime.now()}",
                StepModifier.NONE,
                platform,
                Platform.INTERVALS
            )
        )
        libraryService.deleteLibrary(DeleteLibraryRequest(response.externalData, Platform.INTERVALS))

        Assertions.assertEquals(response.workouts, 23)
        wireMockServer.verify(1, postRequestedFor(urlPathEqualTo("$trainingPeaks/plans/v1/commands/applyplan")))
        wireMockServer.verify(1, postRequestedFor(urlPathEqualTo("$trainingPeaks/plans/v1/commands/removeplan")))
        wireMockServer.verify(3, postRequestedFor(urlPathEqualTo(ProviderHttpStubs.bulkWorkoutsPath)))
        wireMockServer.verify(
            2,
            postRequestedFor(urlPathEqualTo(ProviderHttpStubs.bulkWorkoutsPath))
                .withRequestBody(matchingJsonPath("$[9]"))
        )
        wireMockServer.verify(
            3,
            postRequestedFor(urlPathEqualTo(ProviderHttpStubs.bulkWorkoutsPath))
                .withRequestBody(matchingJsonPath("$[2].folder_id", equalTo("folder-1")))
        )
        wireMockServer.verify(
            2,
            postRequestedFor(urlPathEqualTo(ProviderHttpStubs.bulkWorkoutsPath))
                .withRequestBody(matchingJsonPath("$[3]"))
        )
        wireMockServer.verify(
            1,
            postRequestedFor(urlPathEqualTo(ProviderHttpStubs.bulkWorkoutsPath))
                .withRequestBody(matchingJsonPath("$[0].day", equalTo("0")))
        )
    }

    @Test
    fun `should copy planned workouts to library`() {
        stubCalendarWorkouts(5, LocalDate.parse("2024-03-04"))
        val response = workoutService.copyWorkoutsC2L(
            CopyFromCalendarToLibraryRequest(
                LocalDate.parse("2024-03-04"),
                LocalDate.parse("2024-03-10"),
                "My Test Library ${LocalDateTime.now()}",
                true,
                TrainingType.Companion.DEFAULT_LIST,
                platform,
                Platform.INTERVALS
            )
        )
        libraryService.deleteLibrary(DeleteLibraryRequest(response.externalData, Platform.INTERVALS))

        Assertions.assertEquals(response.copied, 5)
        wireMockServer.verify(
            1,
            postRequestedFor(urlPathEqualTo(ProviderHttpStubs.bulkWorkoutsPath))
                .withRequestBody(matchingJsonPath("$[4].name", equalTo("Synthetic ride 5")))
        )
        wireMockServer.verify(1, getRequestedFor(urlPathEqualTo("$tpWorkouts/2024-03-04/2024-03-10")))
    }

    private fun stubCalendarWorkouts(count: Int, date: LocalDate) {
        val workouts = (1..count).joinToString(",", "[", "]") { id ->
            val workoutDate = date.plusDays((id - 1L) % 7)
            """{"workoutId":"$id","workoutTypeValueId":2,"title":"Synthetic ride $id","workoutDay":"${workoutDate}T00:00:00"}"""
        }
        wireMockServer.stubFor(get(urlPathMatching("$tpWorkouts/[^/]+/[^/]+")).willReturn(json(workouts)))
    }

    private fun json(body: String) = aResponse().withHeader("Content-Type", "application/json").withBody(body)
}
