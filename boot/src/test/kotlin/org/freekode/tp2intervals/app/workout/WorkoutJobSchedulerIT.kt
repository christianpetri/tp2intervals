package org.freekode.tp2intervals.app.workout

import config.BaseSpringITConfig
import org.assertj.core.api.Assertions.assertThat
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.WorkoutScheduledJob
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper

class WorkoutJobSchedulerIT : BaseSpringITConfig() {
    @Autowired
    lateinit var workoutScheduledJob: WorkoutScheduledJob

    @Autowired
    lateinit var scheduleRequestRepository: ScheduleRequestRepository

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Test
    fun test() {
        val request =
            C2CTodayScheduledRequest(listOf(TrainingType.BIKE), true, Platform.INTERVALS, Platform.TRAINING_PEAKS)
        workoutScheduledJob.addRequest(request)

        val requests = workoutScheduledJob.getRequests()

        assertThat(requests).hasSize(1)
        assertThat(objectMapper.readValue(requests.single().requestJson, C2CTodayScheduledRequest::class.java)).isEqualTo(request)

        val service = mock(WorkoutService::class.java)
        WorkoutScheduledJob(service, scheduleRequestRepository, objectMapper).job()
        val invocations = mockingDetails(service).invocations.filter { it.method.name == "copyWorkoutsC2C" }
        assertThat(invocations).hasSize(1)
        val copied = invocations.single().arguments.single() as CopyFromCalendarToCalendarRequest
        assertThat(copied.types).isEqualTo(request.types)
        assertThat(copied.sourcePlatform).isEqualTo(request.sourcePlatform)
        assertThat(copied.targetPlatform).isEqualTo(request.targetPlatform)
        assertThat(copied.skipSynced).isEqualTo(request.skipSynced)
    }
}
