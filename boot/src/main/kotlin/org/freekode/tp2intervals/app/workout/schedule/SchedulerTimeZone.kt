package org.freekode.tp2intervals.app.workout.schedule

import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfigurationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.ZoneId

@Service
class SchedulerTimeZone(
    private val configuration: AppConfigurationRepository,
    private val intervals: IntervalsConfigurationRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun resolve(request: C2CTodayScheduledRequest, requireIntervals: Boolean = false): ZoneId {
        val configured = configuration.getConfiguration(KEY)?.trim().orEmpty()
        if (configured.isNotEmpty()) {
            require(configured in ZoneId.getAvailableZoneIds()) { "Invalid stored scheduler timezone: $configured" }
            return ZoneId.of(configured)
        }
        if (request.sourcePlatform == Platform.INTERVALS || request.targetPlatform == Platform.INTERVALS) {
            try {
                return intervals.calendarTimeZone()
            } catch (e: PlatformException) {
                if (requireIntervals) throw e
                log.warn("Intervals.icu timezone unavailable; scheduled sync uses server timezone: {}", e.message)
            }
        }
        return ZoneId.systemDefault()
    }

    companion object {
        const val KEY = "generic.scheduler-timezone"
    }
}
