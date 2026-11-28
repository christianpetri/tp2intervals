package org.freekode.tp2intervals.app.confguration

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
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadConnectionTestResponse
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration.TrainingPeaksConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.configuration.TrainingPeaksConnectionTestResponse
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service


@Service
class ConfigurationService(
    private val platformConfigurationRepositories: List<PlatformConfigurationRepository>,
    platformInfoRepositories: List<PlatformInfoRepository>,
    private val appConfigurationRepository: AppConfigurationRepository,
    private val debugModeService: DebugModeService,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val platformInfoRepositoryMap = platformInfoRepositories.associateBy { it.platform() }

    fun getConfiguration(key: String): String? = appConfigurationRepository.getConfiguration(key)

    fun getConfigurations(): AppConfiguration = AppConfiguration(
        appConfigurationRepository.getConfigurations().configMap +
            (DebugModeService.DEVELOPER_DEBUG_MODE_KEY to debugModeService.isDeveloperDebugEnabled().toString())
    )

    fun testIntervalsConnection(apiKey: String, athleteId: String): IntervalsConnectionTestResponse {
        val repository = platformConfigurationRepositories
            .filterIsInstance<IntervalsConfigurationRepository>()
            .single()
        return repository.testConnection(apiKey, athleteId)
    }

    fun testTrainerRoadConnection(authCookie: String): TrainerRoadConnectionTestResponse {
        val repository = platformConfigurationRepositories
            .filterIsInstance<TrainerRoadConfigurationRepository>()
            .single()
        return repository.testConnection(authCookie)
    }

    fun testTrainingPeaksConnection(authCookie: String): TrainingPeaksConnectionTestResponse {
        val repository = platformConfigurationRepositories
            .filterIsInstance<TrainingPeaksConfigurationRepository>()
            .single()
        return repository.testConnection(authCookie)
    }

    fun updateConfiguration(request: UpdateConfigurationRequest): List<String> {
        val errors = platformConfigurationRepositories.mapNotNull { updateConfiguration(request, it) }
        if (errors.isEmpty()) handleDebugModeIfNecessary(request)
        return errors
    }

    fun platformInfo() =
        platformInfoRepositoryMap.entries.associate { it.key to it.value.platformInfo() }

    fun platformInfo(platform: Platform): PlatformInfo {
        return platformInfoRepositoryMap[platform]!!.platformInfo()
    }

    private fun handleDebugModeIfNecessary(request: UpdateConfigurationRequest) {
        debugModeService.handleDebugMode(request.configMap)
    }

    private fun updateConfiguration(
        request: UpdateConfigurationRequest,
        repository: PlatformConfigurationRepository
    ): String? {
        return try {
            repository.updateConfig(request)
            null
        } catch (e: PlatformException) {
            "${e.platform.title}: ${e.message}"
        } catch (e: Exception) {
            log.error("Configuration update failed in {} ({})", repository.javaClass.name, e.javaClass.name)
            "Configuration update failed; check the application logs"
        }
    }
}
