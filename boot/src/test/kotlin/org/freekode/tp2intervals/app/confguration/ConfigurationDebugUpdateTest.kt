package org.freekode.tp2intervals.app.confguration

import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.config.DebugModeService
import org.freekode.tp2intervals.domain.config.PlatformConfigurationRepository
import org.freekode.tp2intervals.domain.config.UpdateConfigurationRequest
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class ConfigurationDebugUpdateTest {
    private val platform = mock(PlatformConfigurationRepository::class.java)
    private val debug = mock(DebugModeService::class.java)
    private val service = ConfigurationService(
        listOf(platform),
        emptyList(),
        mock(AppConfigurationRepository::class.java),
        debug,
    )
    private val request = UpdateConfigurationRequest(mapOf(DebugModeService.DEVELOPER_DEBUG_MODE_KEY to "true"))

    @Test
    fun `does not change debug modes when a platform rejects the update`() {
        doThrow(PlatformException(Platform.INTERVALS, "Invalid configuration")).`when`(platform).updateConfig(request)

        assertTrue(service.updateConfiguration(request).isNotEmpty())
        verifyNoInteractions(debug)
    }

    @Test
    fun `does not report success or change debug modes for an exception without a message`() {
        doThrow(NullPointerException()).`when`(platform).updateConfig(request)

        assertTrue(service.updateConfiguration(request).isNotEmpty())
        verifyNoInteractions(debug)
    }

    @Test
    fun `changes debug modes after a successful platform update`() {
        assertTrue(service.updateConfiguration(request).isEmpty())
        verify(debug).handleDebugMode(request.configMap)
    }
}
