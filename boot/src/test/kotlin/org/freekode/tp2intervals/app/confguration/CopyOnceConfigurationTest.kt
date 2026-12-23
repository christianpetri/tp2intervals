package org.freekode.tp2intervals.app.confguration

import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.config.DebugModeService
import org.freekode.tp2intervals.domain.config.PlatformConfigurationRepository
import org.freekode.tp2intervals.domain.config.UpdateConfigurationRequest
import org.freekode.tp2intervals.app.workout.schedule.SchedulerTimeZone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class CopyOnceConfigurationTest {
    private val appConfigurationRepository = mock(AppConfigurationRepository::class.java)
    private val debugModeService = mock(DebugModeService::class.java)
    private val configurationService = ConfigurationService(
        emptyList(),
        emptyList(),
        appConfigurationRepository,
        debugModeService,
    )

    @Test
    fun `rejects invalid scheduler timezone before persisting any settings`() {
        val request = UpdateConfigurationRequest(mapOf(SchedulerTimeZone.KEY to "Not/AZone", "generic.other" to "value"))
        assertTrue(configurationService.updateConfiguration(request).single().contains("timezone"))
        verifyNoInteractions(appConfigurationRepository)
    }

    @Test
    fun `should return 90 day defaults when settings have not been saved`() {
        `when`(
            appConfigurationRepository.getConfiguration(ConfigurationService.COPY_ONCE_LOOKBACK_DAYS_KEY)
        ).thenReturn(null)
        `when`(
            appConfigurationRepository.getConfiguration(ConfigurationService.COPY_ONCE_LOOKAHEAD_DAYS_KEY)
        ).thenReturn(null)

        assertEquals(
            "90",
            configurationService.getConfiguration(ConfigurationService.COPY_ONCE_LOOKBACK_DAYS_KEY)
        )
        assertEquals(
            "90",
            configurationService.getConfiguration(ConfigurationService.COPY_ONCE_LOOKAHEAD_DAYS_KEY)
        )
        assertEquals(CopyOnceWindowSettings(90, 90), configurationService.copyOnceWindowSettings())
    }

    @Test
    fun `should preserve saved settings over defaults`() {
        `when`(
            appConfigurationRepository.getConfiguration(ConfigurationService.COPY_ONCE_LOOKBACK_DAYS_KEY)
        ).thenReturn("30")

        assertEquals(
            "30",
            configurationService.getConfiguration(ConfigurationService.COPY_ONCE_LOOKBACK_DAYS_KEY)
        )
        assertEquals(
            "90",
            configurationService.getConfiguration(ConfigurationService.COPY_ONCE_LOOKAHEAD_DAYS_KEY)
        )
    }

    @Test
    fun `should persist valid boundary values`() {
        val request = UpdateConfigurationRequest(
            mapOf(
                ConfigurationService.COPY_ONCE_LOOKBACK_DAYS_KEY to "1",
                ConfigurationService.COPY_ONCE_LOOKAHEAD_DAYS_KEY to "365",
            )
        )

        val errors = configurationService.updateConfiguration(request)

        assertTrue(errors.isEmpty())
        verify(appConfigurationRepository).updateConfig(request)
    }

    @Test
    fun `should not pass copy once settings to platform repositories`() {
        val platformRepository = mock(PlatformConfigurationRepository::class.java)
        val service = ConfigurationService(
            listOf(platformRepository),
            emptyList(),
            appConfigurationRepository,
            debugModeService,
        )
        val request = UpdateConfigurationRequest(
            mapOf(ConfigurationService.COPY_ONCE_LOOKBACK_DAYS_KEY to "90")
        )

        assertTrue(service.updateConfiguration(request).isEmpty())

        verify(appConfigurationRepository).updateConfig(request)
        verifyNoInteractions(platformRepository)
    }

    @Test
    fun `should reject invalid setting values without persisting`() {
        val invalidValues = listOf(null, "", "0", "366", "1.5", "abc")

        listOf(
            ConfigurationService.COPY_ONCE_LOOKBACK_DAYS_KEY,
            ConfigurationService.COPY_ONCE_LOOKAHEAD_DAYS_KEY,
        ).forEach { key ->
            invalidValues.forEach { value ->
                val repository = mock(AppConfigurationRepository::class.java)
                val service = ConfigurationService(
                    emptyList(),
                    emptyList(),
                    repository,
                    mock(DebugModeService::class.java),
                )
                val request = UpdateConfigurationRequest(mapOf(key to value))

                val errors = service.updateConfiguration(request)

                assertEquals(1, errors.size)
                assertTrue(errors.single().contains(key))
                verify(repository, never()).updateConfig(request)
            }
        }
    }
}
