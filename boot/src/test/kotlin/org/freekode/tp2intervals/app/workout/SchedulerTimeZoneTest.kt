package org.freekode.tp2intervals.app.workout

import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.SchedulerTimeZone
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfigurationRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class SchedulerTimeZoneTest {
    private val config = mock(AppConfigurationRepository::class.java)
    private val intervals = mock(IntervalsConfigurationRepository::class.java)
    private val resolver = SchedulerTimeZone(config, intervals)
    private val request = C2CTodayScheduledRequest(
        listOf(TrainingType.BIKE), true, Platform.TRAINING_PEAKS, Platform.INTERVALS,
    )

    @Test
    fun `manual timezone overrides detected timezone and observes daylight savings`() {
        `when`(config.getConfiguration(SchedulerTimeZone.KEY)).thenReturn("Europe/Zurich")
        val zone = resolver.resolve(request, requireIntervals = true)
        assertEquals(LocalDate.parse("2026-03-29"), Instant.parse("2026-03-28T23:30:00Z").atZone(zone).toLocalDate())
        assertEquals(LocalDate.parse("2026-03-30"), Instant.parse("2026-03-29T22:30:00Z").atZone(zone).toLocalDate())
        verifyNoInteractions(intervals)
    }

    @Test
    fun `detects intervals timezone when no override is set`() {
        `when`(intervals.calendarTimeZone()).thenReturn(ZoneId.of("Europe/Zurich"))
        assertEquals(ZoneId.of("Europe/Zurich"), resolver.resolve(request))
    }

    @Test
    fun `uses server timezone for other jobs and unavailable intervals except copy once`() {
        val other = request.copy(sourcePlatform = Platform.TRAINER_ROAD, targetPlatform = Platform.TRAINING_PEAKS)
        assertEquals(ZoneId.systemDefault(), resolver.resolve(other))
        verifyNoInteractions(intervals)
        `when`(intervals.calendarTimeZone()).thenThrow(PlatformException(Platform.INTERVALS, "unavailable"))
        assertEquals(ZoneId.systemDefault(), resolver.resolve(request))
        assertThrows(PlatformException::class.java) { resolver.resolve(request, requireIntervals = true) }
    }

    @Test
    fun `invalid stored timezone fails instead of silently changing dates`() {
        `when`(config.getConfiguration(SchedulerTimeZone.KEY)).thenReturn("invalid")
        assertThrows(IllegalArgumentException::class.java) { resolver.resolve(request) }
        verifyNoInteractions(intervals)
    }

    @Test
    fun `copy once scheduled day uses the override without looking up intervals`() {
        val zone = ZoneId.of("Europe/Zurich")
        val day = CopyOnceService(emptyList(), mock(JdbcTemplate::class.java)).scheduledDay(zone)
        assertEquals(zone.id, day.timezone)
        assertEquals(LocalDate.now(zone), day.date)
    }
}
