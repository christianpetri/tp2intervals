package org.freekode.tp2intervals.domain.config

import org.slf4j.LoggerFactory
import org.springframework.boot.logging.LogLevel
import org.springframework.boot.logging.LoggingSystem
import org.springframework.stereotype.Component
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.infrastructure.PlatformException


@Component
class DebugModeService(
    private val appConfigurationRepository: AppConfigurationRepository
) {
    private val log = LoggerFactory.getLogger(this.javaClass)
    private var debugEnabled = false
    @Volatile
    private var developerDebugEnabled = false

    companion object {
        const val DEBUG_MODE_KEY = "general.debug-mode"
        const val DEVELOPER_DEBUG_MODE_KEY = "general.developer-debug-mode"
        private const val BODY_LOGGER = "org.freekode.tp2intervals.infrastructure.platform.WorkoutBodyFeignLogger"
    }

    init {
        debugEnabled = appConfigurationRepository.getConfiguration(DEBUG_MODE_KEY)?.toBooleanStrictOrNull() ?: false
        applyLogLevels()
    }

    @Synchronized
    fun handleDebugMode(configMap: Map<String, String?>) {
        fun readBoolean(key: String): Boolean =
            configMap[key]?.toBooleanStrictOrNull()
                ?: throw PlatformException(Platform.GENERIC, "Invalid value for $key")

        val debug = if (configMap.containsKey(DEBUG_MODE_KEY)) readBoolean(DEBUG_MODE_KEY) else debugEnabled
        val developer = if (configMap.containsKey(DEVELOPER_DEBUG_MODE_KEY)) {
            readBoolean(DEVELOPER_DEBUG_MODE_KEY)
        } else {
            developerDebugEnabled
        }
        if (configMap.containsKey(DEBUG_MODE_KEY)) {
            appConfigurationRepository.updateConfig(UpdateConfigurationRequest(mapOf(DEBUG_MODE_KEY to debug.toString())))
        }
        debugEnabled = debug
        developerDebugEnabled = developer
        applyLogLevels()
    }

    fun isDeveloperDebugEnabled(): Boolean = developerDebugEnabled

    private fun applyLogLevels() {
        val system: LoggingSystem = LoggingSystem.get(this::class.java.getClassLoader())
        system.setLogLevel("org.freekode.tp2intervals", if (debugEnabled) LogLevel.DEBUG else LogLevel.INFO)
        system.setLogLevel(BODY_LOGGER, if (developerDebugEnabled) LogLevel.DEBUG else LogLevel.OFF)
        log.info("Debug mode: {}; developer debug mode: {}", debugEnabled, developerDebugEnabled)
    }
}
