package org.freekode.tp2intervals.rest.workout

import io.swagger.v3.oas.annotations.Operation
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.WorkoutScheduledJob
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
class WorkoutScheduledJobController(
    private val workoutScheduledJob: WorkoutScheduledJob,
) {
    @PostMapping("/api/workout/copy-calendar-to-calendar/schedule/preview")
    @Operation(summary = "Preview a recurring Copy once schedule without writing")
    fun previewCopyOnceSchedule(
        @RequestBody request: C2CTodayScheduledRequest,
    ) = workoutScheduledJob.previewCopyOnce(request)

    @PostMapping("/api/workout/copy-calendar-to-calendar/schedule")
    @Operation(
        summary = "Create a recurring calendar sync",
        description = "Creates a persistent schedule that can write repeatedly while the app runs. Obtain explicit approval.",
    )
    fun scheduleC2CTodayRequest(
        @RequestBody request: C2CTodayScheduledRequest,
    ) {
        workoutScheduledJob.addRequest(request)
    }

    @GetMapping("/api/workout/copy-calendar-to-calendar/schedule")
    fun getScheduleRequests() = workoutScheduledJob.getRequests()

    @DeleteMapping("/api/workout/copy-calendar-to-calendar/schedule/{id}")
    @Operation(summary = "Delete a recurring calendar sync", description = "Obtain explicit approval before deleting a schedule.")
    fun deleteScheduleRequest(
        @PathVariable id: Int,
    ) = workoutScheduledJob.deleteRequest(id)
}
