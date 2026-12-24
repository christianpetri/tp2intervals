package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import feign.FeignException
import feign.codec.DecodeException
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.config.PlatformConfigurationRepository
import org.freekode.tp2intervals.domain.config.PlatformInfo
import org.freekode.tp2intervals.domain.config.PlatformInfoRepository
import org.freekode.tp2intervals.domain.config.UpdateConfigurationRequest
import org.freekode.tp2intervals.infrastructure.CatchFeignException
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.CacheConfig
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import java.util.concurrent.TimeUnit

@Service
@CacheConfig(cacheNames = ["platformInfoCache"])
class TrainerRoadConfigurationRepository(
    private val appConfigurationRepository: AppConfigurationRepository,
    private val trainerRoadValidationApiClient: TrainerRoadValidationApiClient,
    private val cacheManager: CacheManager,
) : PlatformConfigurationRepository,
    PlatformInfoRepository {
    override fun platform() = Platform.TRAINER_ROAD

    @CatchFeignException(platform = Platform.TRAINER_ROAD)
    override fun updateConfig(request: UpdateConfigurationRequest) {
        cacheManager.getCache("platformInfoCache")!!.evict(platform().key)
        cacheManager.getCache("trUsernameCache")?.clear()
        cacheManager.getCache("trMemberIdCache")?.clear()
        cacheManager.getCache("trCookieCache")?.clear()
        cacheManager.getCache("trWorkoutCache")?.clear()
        val updatedConfig = request.getByPrefix(platform().key)
        if (updatedConfig.isEmpty()) {
            return
        }
        val currentConfig =
            appConfigurationRepository.getConfigurationByPrefix(platform().key)
        val newConfig = currentConfig.configMap + updatedConfig
        validateConfiguration(newConfig, true)
        appConfigurationRepository.updateConfig(UpdateConfigurationRequest(newConfig))
    }

    @Cacheable(key = "'trainer-road'")
    override fun platformInfo(): PlatformInfo {
        val infoMap =
            mapOf(
                "isValid" to isValid(),
            )
        return PlatformInfo(infoMap)
    }

    fun getConfiguration(): TrainerRoadConfiguration {
        val config = appConfigurationRepository.getConfigurationByPrefix(platform().key)
        return TrainerRoadConfiguration(config)
    }

    @CatchFeignException(platform = Platform.TRAINER_ROAD)
    fun testConnection(authCookie: String): TrainerRoadConnectionTestResponse {
        if (authCookie.isBlank()) {
            throw PlatformException(Platform.TRAINER_ROAD, "Access to the platform is not configured")
        }
        val started = System.nanoTime()
        val response =
            try {
                trainerRoadValidationApiClient.getMemberForConnectionTest(authCookie)
            } catch (e: TrainerRoadBodyCapture.TrainerRoadChallengeException) {
                TrainerRoadConnectionDiagnostics.logResponse(
                    e.status,
                    e.headers,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                    TrainerRoadConnectionDiagnostics.Outcome.HTTP_ERROR,
                )
                throw PlatformException(Platform.TRAINER_ROAD, TrainerRoadConnectionDiagnostics.challengeMessage(e.headers))
            } catch (e: FeignException) {
                TrainerRoadConnectionDiagnostics.logResponse(
                    e.status(),
                    e.responseHeaders(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                    when {
                        e is DecodeException -> TrainerRoadConnectionDiagnostics.Outcome.DECODE_ERROR
                        e.status() <= 0 -> TrainerRoadConnectionDiagnostics.Outcome.TRANSPORT_ERROR
                        else -> TrainerRoadConnectionDiagnostics.Outcome.HTTP_ERROR
                    },
                )
                throw e
            }
        TrainerRoadConnectionDiagnostics.logResponse(
            response.statusCode.value(),
            response.headers.headerSet().associate { it.key to it.value },
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
            TrainerRoadConnectionDiagnostics.Outcome.RESPONSE,
        )
        val member =
            response.body ?: throw PlatformException(Platform.TRAINER_ROAD, "Access Denied")
        if (member.MemberId == -1L) {
            throw PlatformException(Platform.TRAINER_ROAD, "Access Denied")
        }
        val username =
            member.Username?.takeIf { it.isNotBlank() }
                ?: throw PlatformException(Platform.TRAINER_ROAD, "TrainerRoad did not return a username")
        return TrainerRoadConnectionTestResponse(member.MemberId, username)
    }

    private fun isValid(): Boolean {
        try {
            val currentConfig =
                appConfigurationRepository.getConfigurationByPrefix(platform().key)
            validateConfiguration(currentConfig.configMap, false)
            return true
        } catch (e: Exception) {
            return false
        }
    }

    private fun validateConfiguration(
        newConfig: Map<String, String?>,
        ignoreEmpty: Boolean,
    ) {
        val config = TrainerRoadConfiguration(newConfig)
        if (!config.canValidate() && ignoreEmpty) {
            return
        }
        val member = trainerRoadValidationApiClient.getMember(config.authCookie ?: "")
        if (member == null || member.MemberId == -1L) {
            throw PlatformException(Platform.TRAINER_ROAD, "Access Denied")
        }
    }
}
