package org.freekode.tp2intervals.app.workout

import config.captureLogs
import config.mock.ObjectMapperFactory
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.WorkoutScheduledJob
import org.freekode.tp2intervals.app.workout.schedule.ScheduledSyncResult
import org.freekode.tp2intervals.app.workout.schedule.ScheduledSyncFailureReason
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestEntity
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class WorkoutScheduledLoggingTest {
    private fun mockService(): WorkoutService {
        val service = mock(WorkoutService::class.java)
        org.mockito.Mockito.doAnswer { invocation ->
            invocation.getArgument<() -> CopyWorkoutsResponse?>(0).invoke()
        }.`when`(service).runScheduled(org.mockito.ArgumentMatchers.any<() -> CopyWorkoutsResponse?>() ?: { null })
        return service
    }

    @Test
    fun `copy once cannot be scheduled without a preview`() {
        val job = WorkoutScheduledJob(mock(WorkoutService::class.java), mock(ScheduleRequestRepository::class.java), ObjectMapperFactory.objectMapper())
        val request = C2CTodayScheduledRequest(
            listOf(TrainingType.BIKE), true, Platform.TRAINING_PEAKS, Platform.INTERVALS,
            trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
        )
        assertThrows(PlatformException::class.java) { job.addRequest(request) }
    }

    @Test
    fun `idle scheduler stays quiet and failed claimed jobs remain visible without private text`() {
        val service = mockService()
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

    @Test
    fun `scheduled copy once records actionable categories without private error text`() {
        val failures = listOf(
            CopyOnceSourceChangedException(Platform.TRAINING_PEAKS) to ScheduledSyncFailureReason.COPY_ONCE_SOURCE_CHANGED,
            CopyOncePendingException(Platform.INTERVALS, "Private workout", 403) to ScheduledSyncFailureReason.COPY_ONCE_PENDING,
            PlatformException(Platform.INTERVALS, "Private workout") to ScheduledSyncFailureReason.COPY_ONCE_FAILED,
        )
        for ((failure, reason) in failures) {
            val service = mockService()
            val repository = mock(ScheduleRequestRepository::class.java)
            val mapper = ObjectMapperFactory.objectMapper()
            val request = C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE), true, Platform.TRAINING_PEAKS, Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                copyOnceSourceAccount = "tp", copyOnceTargetAccount = "icu",
                copyOncePolicyVersion = 1,
            )
            `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
            `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
            `when`(service.executeScheduledCopyOnce(request)).thenThrow(failure)
            val logs = captureLogs(WorkoutScheduledJob::class.java) {
                WorkoutScheduledJob(service, repository, mapper).job()
            }
            val result = org.mockito.Mockito.mockingDetails(repository).invocations.single { it.method.name == "updateLastResult" }
            val json = result.arguments[1] as String
            val saved = mapper.readValue(json, ScheduledSyncResult::class.java)
            assertTrue(saved.failureReason == reason)
            assertTrue(saved.failurePlatform == failure.platform)
            if (reason == ScheduledSyncFailureReason.COPY_ONCE_PENDING) assertTrue(saved.providerHttpStatus == 403)
            assertTrue(logs.any { it.contains(reason.name) })
            assertFalse(logs.any { it.contains("Private workout") })
            assertFalse(json.contains("Private workout"))
        }
    }
}
