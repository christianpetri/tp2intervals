package org.freekode.tp2intervals.app.workout

import config.captureLogs
import config.mock.ObjectMapperFactory
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.WorkoutScheduledJob
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestEntity
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestRepository
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class WorkoutScheduledLoggingTest {
    @Test
    fun `copy once cannot be scheduled`() {
        val job = WorkoutScheduledJob(mock(WorkoutService::class.java), mock(ScheduleRequestRepository::class.java), ObjectMapperFactory.objectMapper())
        val request = C2CTodayScheduledRequest(
            listOf(TrainingType.BIKE), true, Platform.TRAINING_PEAKS, Platform.INTERVALS,
            trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
        )
        assertThrows(IllegalArgumentException::class.java) { job.addRequest(request) }
    }

    @Test
    fun `idle scheduler stays quiet and failed claimed jobs remain visible without private text`() {
        val service = mock(WorkoutService::class.java)
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val request = C2CTodayScheduledRequest(
            listOf(TrainingType.BIKE), true, Platform.TRAINER_ROAD, Platform.TRAINING_PEAKS,
        )
        val saved = ScheduleRequestEntity(1, mapper.writeValueAsString(request))
        `when`(repository.findAll()).thenReturn(emptyList(), listOf(saved), listOf(saved))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(0, 1)
        `when`(service.copyWorkoutsC2C(request.forToday())).thenThrow(IllegalStateException("Private workout"))
        val job = WorkoutScheduledJob(service, repository, mapper)

        assertTrue(captureLogs(WorkoutScheduledJob::class.java) { job.job(); job.job() }.isEmpty())
        val messages = captureLogs(WorkoutScheduledJob::class.java) { job.job() }

        assertTrue(messages.any { it.contains("Running scheduled sync job") })
        assertTrue(messages.any { it.contains("Failed to process scheduled request") && it.contains("IllegalStateException") })
        assertFalse(messages.any { it.contains("Private workout") })
    }
}
