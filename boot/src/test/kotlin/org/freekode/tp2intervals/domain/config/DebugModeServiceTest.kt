package org.freekode.tp2intervals.domain.config

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.WorkoutBodyFeignLogger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.slf4j.LoggerFactory

class DebugModeServiceTest {
    @Test
    fun `modes are independent and developer mode resets on restart`() {
        val appLogger = LoggerFactory.getLogger("org.freekode.tp2intervals") as Logger
        val bodyLogger = LoggerFactory.getLogger(WorkoutBodyFeignLogger::class.java) as Logger
        val oldAppLevel = appLogger.level
        val oldBodyLevel = bodyLogger.level
        try {
            val repository = mock(AppConfigurationRepository::class.java)
            val service = DebugModeService(repository)
            service.handleDebugMode(mapOf(DebugModeService.DEBUG_MODE_KEY to "true"))
            assertEquals(Level.DEBUG, appLogger.level)
            assertEquals(Level.OFF, bodyLogger.level)
            verify(repository).updateConfig(UpdateConfigurationRequest(mapOf(DebugModeService.DEBUG_MODE_KEY to "true")))

            service.handleDebugMode(mapOf(DebugModeService.DEVELOPER_DEBUG_MODE_KEY to "true"))
            assertTrue(service.isDeveloperDebugEnabled())
            assertEquals(Level.DEBUG, bodyLogger.level)
            service.handleDebugMode(mapOf(DebugModeService.DEBUG_MODE_KEY to "false"))
            assertTrue(service.isDeveloperDebugEnabled())
            assertEquals(Level.INFO, appLogger.level)
            assertEquals(Level.DEBUG, bodyLogger.level)
            verify(repository).updateConfig(UpdateConfigurationRequest(mapOf(DebugModeService.DEBUG_MODE_KEY to "false")))
            verify(repository).getConfiguration(DebugModeService.DEBUG_MODE_KEY)
            verifyNoMoreInteractions(repository)

            val restarted = DebugModeService(repository)
            assertFalse(restarted.isDeveloperDebugEnabled())
            assertEquals(Level.OFF, bodyLogger.level)
        } finally {
            appLogger.level = oldAppLevel
            bodyLogger.level = oldBodyLevel
        }
    }

    @Test
    fun `invalid values are rejected before either mode changes`() {
        val appLogger = LoggerFactory.getLogger("org.freekode.tp2intervals") as Logger
        val bodyLogger = LoggerFactory.getLogger(WorkoutBodyFeignLogger::class.java) as Logger
        val oldAppLevel = appLogger.level
        val oldBodyLevel = bodyLogger.level
        try {
            val repository = mock(AppConfigurationRepository::class.java)
            val service = DebugModeService(repository)
            assertThrows(PlatformException::class.java) {
                service.handleDebugMode(mapOf(
                    DebugModeService.DEBUG_MODE_KEY to "true",
                    DebugModeService.DEVELOPER_DEBUG_MODE_KEY to "invalid",
                ))
            }
            assertFalse(service.isDeveloperDebugEnabled())
            assertEquals(Level.INFO, appLogger.level)
            assertEquals(Level.OFF, bodyLogger.level)
            verify(repository).getConfiguration(DebugModeService.DEBUG_MODE_KEY)
            verifyNoMoreInteractions(repository)
        } finally {
            appLogger.level = oldAppLevel
            bodyLogger.level = oldBodyLevel
        }
    }
}
