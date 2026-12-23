package org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration

import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.config.PlatformConfigurationRepository
import org.freekode.tp2intervals.domain.config.PlatformInfo
import org.freekode.tp2intervals.domain.config.PlatformInfoRepository
import org.freekode.tp2intervals.domain.config.UpdateConfigurationRequest
import org.freekode.tp2intervals.infrastructure.CatchFeignException
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.utils.Auth
import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.CacheConfig
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import java.time.DateTimeException
import java.time.ZoneId

@Service
@CacheConfig(cacheNames = ["platformInfoCache"])
class IntervalsConfigurationRepository(
    private val appConfigurationRepository: AppConfigurationRepository,
    private val intervalsAthleteApiClient: IntervalsAthleteApiClient,
    private val cacheManager: CacheManager,
) : PlatformConfigurationRepository, PlatformInfoRepository {
    override fun platform() = Platform.INTERVALS

    @CatchFeignException(platform = Platform.INTERVALS)
    override fun updateConfig(request: UpdateConfigurationRequest) {
        cacheManager.getCache("platformInfoCache")!!.evict(platform().key)
        val updatedConfig = request.getByPrefix(platform().key)
        if (updatedConfig.isEmpty()) return
        val credentialKeys = listOf("intervals.api-key", "intervals.athlete-id")
        val normalized = updatedConfig.mapValues { (key, value) ->
            if (key in credentialKeys && value.isNullOrBlank()) null else value
        }
        val currentConfig = appConfigurationRepository.getConfigurationByPrefix(platform().key)
        val newConfig = currentConfig.configMap + normalized
        val apiKey = newConfig["intervals.api-key"]
        val athleteId = newConfig["intervals.athlete-id"]
        if (apiKey.isNullOrBlank() != athleteId.isNullOrBlank()) {
            throw PlatformException(platform(), "Enter both an API key and athlete ID, or leave both empty")
        }
        if (!apiKey.isNullOrBlank()) validateConfiguration(newConfig)
        appConfigurationRepository.updateConfig(UpdateConfigurationRequest(newConfig))
    }

    @Cacheable(key = "'intervals'")
    override fun platformInfo(): PlatformInfo {
        val infoMap = mapOf(
            "isValid" to isValid(),
        )
        return PlatformInfo(infoMap)
    }

    fun getConfiguration(): IntervalsConfiguration {
        val config = appConfigurationRepository.getConfigurationByPrefix(platform().key)
        if (config.find("intervals.api-key").isNullOrBlank() ||
            config.find("intervals.athlete-id").isNullOrBlank()
        ) {
            throw PlatformException(platform(), "Access to the platform is not configured")
        }
        return IntervalsConfiguration(config)
    }

    @CatchFeignException(platform = Platform.INTERVALS)
    fun calendarTimeZone(): ZoneId {
        val config = getConfiguration()
        val athlete = validateAthlete(config.apiKey, config.athleteId)
        val timezone = (athlete["timezone"] as? String)?.takeIf { it.isNotBlank() }
            ?: throw PlatformException(Platform.INTERVALS, "The athlete timezone is unavailable; select a date range manually")
        return try {
            ZoneId.of(timezone)
        } catch (e: DateTimeException) {
            throw PlatformException(Platform.INTERVALS, "The athlete timezone is invalid; select a date range manually")
        }
    }

    @CatchFeignException(platform = Platform.INTERVALS)
    fun testConnection(apiKey: String, athleteId: String): IntervalsConnectionTestResponse {
        if (apiKey.isBlank() || athleteId.isBlank()) {
            throw PlatformException(Platform.INTERVALS, "Enter an API key and athlete ID")
        }
        val athlete = validateAthlete(apiKey, athleteId)
        val name = (athlete["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val timezone = (athlete["timezone"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return IntervalsConnectionTestResponse(name, timezone)
    }

    private fun isValid(): Boolean {
        try {
            val currentConfig =
                appConfigurationRepository.getConfigurationByPrefix(platform().key)
            validateConfiguration(currentConfig.configMap)
            return true
        } catch (e: PlatformException) {
            return false
        }
    }

    private fun validateConfiguration(newConfig: Map<String, String?>) {
        val intervalsConfig: IntervalsConfiguration
        try {
            intervalsConfig = IntervalsConfiguration(newConfig)
        } catch (e: NullPointerException) {
            throw PlatformException(platform(), "Access to the platform is not configured")
        }

        validateAthlete(intervalsConfig.apiKey, intervalsConfig.athleteId)
    }

    private fun validateAthlete(apiKey: String, athleteId: String): Map<String, Any> {
        val athlete = intervalsAthleteApiClient.getAthlete(athleteId, Auth.getAuthorizationHeader(apiKey))
        if (athlete.isNullOrEmpty()) {
            throw PlatformException(Platform.INTERVALS, "Athlete not found or access denied")
        }
        return athlete
    }
}
