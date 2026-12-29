package org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration

import org.freekode.tp2intervals.app.confguration.ConfigurationService
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.config.AppConfiguration
import org.freekode.tp2intervals.domain.config.DebugModeService
import org.freekode.tp2intervals.domain.config.UpdateConfigurationRequest
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.TrainerRoadMemberDTO
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadValidationApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration.TrainingPeaksConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration.TrainingPeaksTestApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.token.TrainingPeaksTokenApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.token.TrainingPeaksUserTokenDTO
import org.freekode.tp2intervals.infrastructure.utils.Auth
import org.freekode.tp2intervals.rest.configuration.ConfigurationController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

class IntervalsConnectionTest {
    private val configuration = mock(AppConfigurationRepository::class.java)
    private val client = mock(IntervalsAthleteApiClient::class.java)
    private val cache = mock(CacheManager::class.java)
    private val repository = IntervalsConfigurationRepository(configuration, client, cache)

    @Test
    fun `tests supplied credentials without saving or changing caches`() {
        val authorization = Auth.getAuthorizationHeader("test-key")
        `when`(client.getAthlete("i123", authorization)).thenReturn(
            mapOf("id" to "i123", "name" to "  Example Athlete  ", "timezone" to "Europe/Zurich", "email" to "private@example.test")
        )

        assertEquals(IntervalsConnectionTestResponse("Example Athlete", "Europe/Zurich"), repository.testConnection("test-key", "i123"))

        verify(client).getAthlete("i123", authorization)
        verifyNoInteractions(configuration, cache)
    }

    @Test
    fun `verifies a valid athlete without a usable display name`() {
        val authorization = Auth.getAuthorizationHeader("test-key")
        for (athlete in listOf(mapOf("id" to "i123"), mapOf("name" to "  "), mapOf("name" to 123))) {
            `when`(client.getAthlete("i123", authorization)).thenReturn(athlete)
            assertEquals(IntervalsConnectionTestResponse(null), repository.testConnection("test-key", "i123"))
        }
        verifyNoInteractions(configuration, cache)
    }

    @Test
    fun `connection endpoint returns the display name`() {
        val service = mock(ConfigurationService::class.java)
        `when`(service.testIntervalsConnection("test-key", "i123"))
            .thenReturn(IntervalsConnectionTestResponse("Example Athlete"))
        val mvc = MockMvcBuilders.standaloneSetup(ConfigurationController(service)).build()

        mvc.perform(
            post("/api/configuration/intervals/test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"apiKey":"test-key","athleteId":"i123"}""")
        )
            .andExpect(status().isOk)
            .andExpect(content().json("""{"name":"Example Athlete"}""", true))
    }

    @Test
    fun `rejects missing credentials and missing athlete response`() {
        assertThrows(PlatformException::class.java) { repository.testConnection(" ", "i123") }
        assertThrows(PlatformException::class.java) { repository.testConnection("test-key", "") }
        verifyNoInteractions(client, configuration, cache)

        `when`(client.getAthlete("i123", Auth.getAuthorizationHeader("test-key"))).thenReturn(null)
        assertThrows(PlatformException::class.java) { repository.testConnection("test-key", "i123") }
        verifyNoInteractions(configuration, cache)
    }

    @Test
    fun `does not save or report valid when the athlete is missing`() {
        val values = mapOf(
            "intervals.api-key" to "test-key", "intervals.athlete-id" to "i123",
            "intervals.power-range" to "0", "intervals.hr-range" to "0", "intervals.pace-range" to "0",
        )
        `when`(configuration.getConfigurationByPrefix("intervals")).thenReturn(AppConfiguration(values))
        `when`(cache.getCache("platformInfoCache")).thenReturn(mock(Cache::class.java))
        val request = UpdateConfigurationRequest(mapOf("intervals.athlete-id" to "i123"))

        for (response in listOf<Map<String, Any>?>(null, emptyMap())) {
            `when`(client.getAthlete("i123", Auth.getAuthorizationHeader("test-key"))).thenReturn(response)
            assertThrows(PlatformException::class.java) { repository.updateConfig(request) }
            org.junit.jupiter.api.Assertions.assertEquals(false, repository.platformInfo().infoMap["isValid"])
        }
        assertFalse(mockingDetails(configuration).invocations.any { it.method.name == "updateConfig" })
    }

    @Test
    fun `saves settings without Intervals credentials and does not contact Intervals`() {
        val ranges = mapOf(
            "intervals.power-range" to "0", "intervals.hr-range" to "0", "intervals.pace-range" to "0",
        )
        `when`(configuration.getConfigurationByPrefix("intervals")).thenReturn(AppConfiguration(ranges))
        `when`(cache.getCache("platformInfoCache")).thenReturn(mock(Cache::class.java))
        val request = UpdateConfigurationRequest(
            mapOf("intervals.api-key" to null, "intervals.athlete-id" to null)
        )

        repository.updateConfig(request)

        verify(configuration).updateConfig(UpdateConfigurationRequest(ranges + request.configMap))
        verifyNoInteractions(client)
    }

    @Test
    fun `rejects partial Intervals credentials without saving or calling the provider`() {
        val ranges = mapOf(
            "intervals.power-range" to "0", "intervals.hr-range" to "0", "intervals.pace-range" to "0",
        )
        `when`(configuration.getConfigurationByPrefix("intervals")).thenReturn(AppConfiguration(ranges))
        `when`(cache.getCache("platformInfoCache")).thenReturn(mock(Cache::class.java))

        for (credentials in listOf(
            mapOf("intervals.api-key" to "test-key", "intervals.athlete-id" to null),
            mapOf("intervals.api-key" to null, "intervals.athlete-id" to "i123"),
        )) {
            assertThrows(PlatformException::class.java) {
                repository.updateConfig(UpdateConfigurationRequest(credentials))
            }
        }
        assertFalse(mockingDetails(configuration).invocations.any { it.method.name == "updateConfig" })
        verifyNoInteractions(client)
    }

    @Test
    fun `reports unconfigured Intervals when a feature requests it`() {
        `when`(configuration.getConfigurationByPrefix("intervals")).thenReturn(AppConfiguration(emptyMap()))

        val error = assertThrows(PlatformException::class.java) { repository.getConfiguration() }

        assertEquals("Access to the platform is not configured", error.message)
        verifyNoInteractions(client)
    }

    @Test
    fun `configuration endpoint saves TrainerRoad and TrainingPeaks without Intervals`() {
        val trainerRoadClient = mock(TrainerRoadValidationApiClient::class.java)
        val tokenClient = mock(TrainingPeaksTokenApiClient::class.java)
        val trainerRoad = TrainerRoadConfigurationRepository(configuration, trainerRoadClient, cache)
        val trainingPeaks = TrainingPeaksConfigurationRepository(
            configuration, tokenClient, mock(TrainingPeaksTestApiClient::class.java), cache,
        )
        `when`(cache.getCache("platformInfoCache")).thenReturn(mock(Cache::class.java))
        `when`(configuration.getConfigurationByPrefix("intervals")).thenReturn(AppConfiguration(mapOf(
            "intervals.power-range" to "0", "intervals.hr-range" to "0", "intervals.pace-range" to "0",
        )))
        `when`(configuration.getConfigurationByPrefix("trainer-road")).thenReturn(AppConfiguration(emptyMap()))
        `when`(configuration.getConfigurationByPrefix("training-peaks")).thenReturn(
            AppConfiguration(mapOf("training-peaks.copy-plan-days-shift" to "0"))
        )
        `when`(trainerRoadClient.getMember("SharedTrainerRoadAuth=test")).thenReturn(TrainerRoadMemberDTO(1, "test"))
        `when`(tokenClient.getToken("Production_tpAuth=test")).thenReturn(TrainingPeaksUserTokenDTO("test-token"))
        val service = ConfigurationService(
            listOf(repository, trainerRoad, trainingPeaks), emptyList(), configuration, mock(DebugModeService::class.java)
        )
        val mvc = MockMvcBuilders.standaloneSetup(ConfigurationController(service)).build()

        mvc.perform(
            put("/api/configuration").contentType(MediaType.APPLICATION_JSON).content(
                """{"config":{"intervals.api-key":null,"intervals.athlete-id":null,"trainer-road.auth-cookie":"SharedTrainerRoadAuth=test","training-peaks.auth-cookie":"Production_tpAuth=test"}}"""
            )
        ).andExpect(status().isOk)

        verify(trainerRoadClient).getMember("SharedTrainerRoadAuth=test")
        verify(tokenClient).getToken("Production_tpAuth=test")
        verify(configuration).updateConfig(UpdateConfigurationRequest(
            mapOf("trainer-road.auth-cookie" to "SharedTrainerRoadAuth=test")
        ))
        verify(configuration).updateConfig(UpdateConfigurationRequest(mapOf(
            "training-peaks.copy-plan-days-shift" to "0", "training-peaks.auth-cookie" to "Production_tpAuth=test",
        )))
        verifyNoInteractions(client)
    }
}
