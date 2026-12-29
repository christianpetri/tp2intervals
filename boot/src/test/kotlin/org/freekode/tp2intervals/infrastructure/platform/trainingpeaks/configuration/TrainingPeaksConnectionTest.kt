package org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration

import config.mock.ObjectMapperFactory
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.token.TrainingPeaksTokenApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.token.TrainingPeaksUserTokenDTO
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.user.TrainingPeaksUserApiClient
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.user.TrainingPeaksUserDTO
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.user.TrainingPeaksUserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager

class TrainingPeaksConnectionTest {
    private val configuration = mock(AppConfigurationRepository::class.java)
    private val tokenClient = mock(TrainingPeaksTokenApiClient::class.java)
    private val userClient = mock(TrainingPeaksTestApiClient::class.java)
    private val caches = mock(CacheManager::class.java)
    private val repository = TrainingPeaksConfigurationRepository(configuration, tokenClient, userClient, caches)

    @Test
    fun `successful test returns account details and invalidates saved account caches`() {
        val platformCache = mock(Cache::class.java)
        val userCache = mock(Cache::class.java)
        val tokenCache = mock(Cache::class.java)
        `when`(caches.getCache("platformInfoCache")).thenReturn(platformCache)
        `when`(caches.getCache("tpUserCache")).thenReturn(userCache)
        `when`(caches.getCache("tpAccessTokenCache")).thenReturn(tokenCache)
        `when`(tokenClient.getToken("test-cookie")).thenReturn(TrainingPeaksUserTokenDTO("test-token"))
        `when`(userClient.getUser("Bearer test-token")).thenReturn(
            mapOf(
                "user" to
                    mapOf(
                        "userName" to "Example",
                        "timeZone" to "Europe/Zurich",
                        "settings" to mapOf("account" to mapOf("isAthlete" to true, "isPremium" to false)),
                    ),
            ),
        )

        assertEquals(
            TrainingPeaksConnectionTestResponse(true, "Example", true, false, "Europe/Zurich"),
            repository.testConnection("test-cookie"),
        )
        verify(platformCache).evict("training-peaks")
        verify(userCache).evict("singleton")
        verify(tokenCache).evict("singleton")
        verifyNoInteractions(configuration)
    }

    @Test
    fun `failed test does not invalidate cached account`() {
        `when`(tokenClient.getToken("bad-cookie")).thenReturn(TrainingPeaksUserTokenDTO(null))
        assertThrows(PlatformException::class.java) { repository.testConnection("bad-cookie") }
        verifyNoInteractions(caches, userClient, configuration)
    }

    @Test
    fun `user response preserves timezone and does not infer a missing tier`() {
        val mapper = ObjectMapperFactory.objectMapper()
        val dto =
            mapper.readValue(
                """{"user":{"userId":123,"timeZone":"Europe/Zurich"},"accountStatus":{"isAthlete":true}}""",
                TrainingPeaksUserDTO::class.java,
            )
        assertEquals("Europe/Zurich", dto.timeZone)
        assertNull(dto.accountStatus.isPremium)
    }

    @Test
    fun `user repository reads provider nested tier with a root status fallback`() {
        val mapper = ObjectMapperFactory.objectMapper()
        val client = mock(TrainingPeaksUserApiClient::class.java)
        val repository = TrainingPeaksUserRepository(client)
        val nested =
            mapper.readValue(
                """{"user":{"userId":123,"timeZone":"Europe/Zurich","settings":{"account":{"isPremium":false}}},"accountStatus":{"isAthlete":true}}""",
                TrainingPeaksUserDTO::class.java,
            )
        val fallback =
            mapper.readValue(
                """{"user":{"userId":123},"accountStatus":{"isAthlete":true,"isPremium":true}}""",
                TrainingPeaksUserDTO::class.java,
            )
        `when`(client.getUser()).thenReturn(nested, fallback)
        assertEquals(false, repository.getUser().isPremium)
        assertEquals(true, repository.getUser().isPremium)
    }
}
