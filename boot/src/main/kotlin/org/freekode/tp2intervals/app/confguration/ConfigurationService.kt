package org.freekode.tp2intervals.app.confguration

import org.freekode.tp2intervals.app.workout.schedule.SchedulerTimeZone
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.config.AppConfiguration
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.config.DebugModeService
import org.freekode.tp2intervals.domain.config.PlatformConfigurationRepository
import org.freekode.tp2intervals.domain.config.PlatformInfo
import org.freekode.tp2intervals.domain.config.PlatformInfoRepository
import org.freekode.tp2intervals.domain.config.UpdateConfigurationRequest
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConnectionTestResponse
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadCalendarConnectionService
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadConnectionTestResponse
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration.TrainingPeaksConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration.TrainingPeaksConnectionTestResponse
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.ZoneId

data class CopyOnceWindowSettings(
    val lookbackDays: Int = 90,
    val lookaheadDays: Int = 90,
) {
    init {
        require(lookbackDays in 1..365)
        require(lookaheadDays in 1..365)
    }
}

@Service
class ConfigurationService(
    private val platformConfigurationRepositories: List<PlatformConfigurationRepository>,
    platformInfoRepositories: List<PlatformInfoRepository>,
    private val appConfigurationRepository: AppConfigurationRepository,
    private val debugModeService: DebugModeService,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val platformInfoRepositoryMap = platformInfoRepositories.associateBy { it.platform() }
    private val trainerRoadCalendarConnection = TrainerRoadCalendarConnectionService()

    fun getConfiguration(key: String): String? = appConfigurationRepository.getConfiguration(key) ?: copyOnceSettingDefaults[key]

    fun copyOnceWindowSettings(): CopyOnceWindowSettings =
        CopyOnceWindowSettings(
            getValidatedCopyOnceSetting(COPY_ONCE_LOOKBACK_DAYS_KEY),
            getValidatedCopyOnceSetting(COPY_ONCE_LOOKAHEAD_DAYS_KEY),
        )

    fun getConfigurations(): AppConfiguration =
        AppConfiguration(
            appConfigurationRepository.getConfigurations().configMap +
                (DebugModeService.DEVELOPER_DEBUG_MODE_KEY to debugModeService.isDeveloperDebugEnabled().toString()),
        )

    fun testIntervalsConnection(
        apiKey: String,
        athleteId: String,
    ): IntervalsConnectionTestResponse {
        val repository =
            platformConfigurationRepositories
                .filterIsInstance<IntervalsConfigurationRepository>()
                .single()
        return repository.testConnection(apiKey, athleteId)
    }

    fun testTrainerRoadConnection(authCookie: String): TrainerRoadConnectionTestResponse {
        val repository =
            platformConfigurationRepositories
                .filterIsInstance<TrainerRoadConfigurationRepository>()
                .single()
        return repository.testConnection(authCookie)
    }

    fun testTrainerRoadCalendarConnection(calendarFeed: String) {
        trainerRoadCalendarConnection.test(calendarFeed)
    }

    fun testTrainingPeaksConnection(authCookie: String): TrainingPeaksConnectionTestResponse {
        val repository =
            platformConfigurationRepositories
                .filterIsInstance<TrainingPeaksConfigurationRepository>()
                .single()
        return repository.testConnection(authCookie)
    }

    fun updateConfiguration(request: UpdateConfigurationRequest): List<String> {
        val timezone = request.configMap[SchedulerTimeZone.KEY]?.trim()
        if (!timezone.isNullOrEmpty() && timezone !in ZoneId.getAvailableZoneIds()) {
            return listOf("Scheduler timezone must be a valid IANA timezone, for example Europe/Zurich")
        }
        val copyOnceSettings = request.configMap.filterKeys { it in copyOnceSettingDefaults }
        val copyOnceSettingErrors =
            copyOnceSettings.mapNotNull { (key, value) ->
                validateCopyOnceSetting(key, value)
            }
        if (copyOnceSettingErrors.isNotEmpty()) {
            return copyOnceSettingErrors
        }
        if (copyOnceSettings.isNotEmpty()) {
            appConfigurationRepository.updateConfig(UpdateConfigurationRequest(copyOnceSettings))
        }

        val platformRequest =
            UpdateConfigurationRequest(
                request.configMap.filterKeys { it !in copyOnceSettingDefaults },
            )
        val errors =
            if (platformRequest.configMap.isEmpty()) {
                emptyList()
            } else {
                platformConfigurationRepositories.mapNotNull { updateConfiguration(platformRequest, it) }
            }
        if (errors.isEmpty() && platformRequest.configMap.isNotEmpty()) {
            handleDebugModeIfNecessary(platformRequest)
        }
        return errors
    }

    fun platformInfo() = platformInfoRepositoryMap.entries.associate { it.key to it.value.platformInfo() }

    fun platformInfo(platform: Platform): PlatformInfo = platformInfoRepositoryMap[platform]!!.platformInfo()

    private fun handleDebugModeIfNecessary(request: UpdateConfigurationRequest) {
        debugModeService.handleDebugMode(request.configMap)
    }

    private fun updateConfiguration(
        request: UpdateConfigurationRequest,
        repository: PlatformConfigurationRepository,
    ): String? =
        try {
            repository.updateConfig(request)
            null
        } catch (e: PlatformException) {
            "${e.platform.title}: ${e.message}"
        } catch (e: Exception) {
            log.error("Configuration update failed in {} ({})", repository.javaClass.name, e.javaClass.name)
            "Configuration update failed; check the application logs"
        }

    private fun validateCopyOnceSetting(
        key: String,
        value: String?,
    ): String? {
        val days =
            value
                ?.takeIf { it.matches(copyOnceSettingPattern) }
                ?.toIntOrNull()
        return if (days != null && days in MIN_COPY_ONCE_DAYS..MAX_COPY_ONCE_DAYS) {
            null
        } else {
            "$key must be an integer between $MIN_COPY_ONCE_DAYS and $MAX_COPY_ONCE_DAYS"
        }
    }

    private fun getValidatedCopyOnceSetting(key: String): Int {
        val value = getConfiguration(key)
        val error = validateCopyOnceSetting(key, value)
        if (error != null) {
            throw IllegalStateException("Invalid stored application setting: $error")
        }
        return requireNotNull(value).toInt()
    }

    companion object {
        const val COPY_ONCE_LOOKBACK_DAYS_KEY = "copyOnceLookbackDays"
        const val COPY_ONCE_LOOKAHEAD_DAYS_KEY = "copyOnceLookaheadDays"

        private const val DEFAULT_COPY_ONCE_DAYS = "90"
        private const val MIN_COPY_ONCE_DAYS = 1
        private const val MAX_COPY_ONCE_DAYS = 365
        private val copyOnceSettingPattern = Regex("\\d+")
        private val copyOnceSettingDefaults =
            mapOf(
                COPY_ONCE_LOOKBACK_DAYS_KEY to DEFAULT_COPY_ONCE_DAYS,
                COPY_ONCE_LOOKAHEAD_DAYS_KEY to DEFAULT_COPY_ONCE_DAYS,
            )
    }
}
