package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import org.freekode.tp2intervals.domain.config.AppConfiguration
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.config.UpdateConfigurationRequest
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.TrainerRoadMemberDTO
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager

class TrainerRoadCalendarSettingsTest {
    @Test
    fun `saves a calendar code without validating an unchanged auth cookie`() {
        val configuration = mock(AppConfigurationRepository::class.java)
        val client = mock(TrainerRoadValidationApiClient::class.java)
        val cache = mock(CacheManager::class.java)
        `when`(cache.getCache("platformInfoCache")).thenReturn(mock(Cache::class.java))
        val current =
            mapOf(
                "trainer-road.auth-cookie" to "SharedTrainerRoadAuth=expired",
                "trainer-road.remove-html-tags" to "true",
            )
        `when`(configuration.getConfigurationByPrefix("trainer-road")).thenReturn(AppConfiguration(current))
        val update = current + ("trainer-road.calendar-feed" to "calendar-code")

        TrainerRoadConfigurationRepository(configuration, client, cache).updateConfig(UpdateConfigurationRequest(update))

        verify(configuration).updateConfig(UpdateConfigurationRequest(update))
        verifyNoInteractions(client)
    }

    @Test
    fun `validates a changed auth cookie even when the calendar code also changes`() {
        val configuration = mock(AppConfigurationRepository::class.java)
        val client = mock(TrainerRoadValidationApiClient::class.java)
        val cache = mock(CacheManager::class.java)
        `when`(cache.getCache("platformInfoCache")).thenReturn(mock(Cache::class.java))
        `when`(configuration.getConfigurationByPrefix("trainer-road")).thenReturn(AppConfiguration(emptyMap()))
        `when`(client.getMember("SharedTrainerRoadAuth=new")).thenReturn(TrainerRoadMemberDTO(42, "athlete"))
        val update =
            mapOf(
                "trainer-road.auth-cookie" to "SharedTrainerRoadAuth=new",
                "trainer-road.calendar-feed" to "calendar-code",
            )

        TrainerRoadConfigurationRepository(configuration, client, cache).updateConfig(UpdateConfigurationRequest(update))

        verify(client).getMember("SharedTrainerRoadAuth=new")
        verify(configuration).updateConfig(UpdateConfigurationRequest(update))
    }
}
