package org.freekode.tp2intervals.rest.acitivity

import io.swagger.v3.oas.annotations.Operation
import org.freekode.tp2intervals.app.activity.ActivityService
import org.freekode.tp2intervals.app.activity.CopyActivitiesRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
class ActivityController(
    private val activityService: ActivityService,
) {
    @PostMapping("/api/activities/copy")
    @Operation(summary = "Copy activities", description = "Writes to the target provider. Obtain explicit approval.")
    fun syncActivities(
        @RequestBody request: CopyActivitiesRequest,
    ) = activityService.syncActivities(request)
}
