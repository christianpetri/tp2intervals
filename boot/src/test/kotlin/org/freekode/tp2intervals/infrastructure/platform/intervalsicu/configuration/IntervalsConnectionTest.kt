package org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration

import org.freekode.tp2intervals.app.confguration.ConfigurationService
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.config.AppConfiguration
import org.freekode.tp2intervals.domain.config.UpdateConfigurationRequest
import org.freekode.tp2intervals.infrastructure.PlatformException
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
            mapOf("id" to "i123", "name" to "  Example Athlete  ", "email" to "private@example.test")
        )

        assertEquals(IntervalsConnectionTestResponse("Example Athlete"), repository.testConnection("test-key", "i123"))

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
}
