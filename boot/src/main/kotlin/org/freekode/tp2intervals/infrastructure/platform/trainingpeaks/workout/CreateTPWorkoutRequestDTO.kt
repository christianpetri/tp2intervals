package org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout

import com.fasterxml.jackson.annotation.JsonInclude
import org.freekode.tp2intervals.domain.activity.Activity
import org.freekode.tp2intervals.domain.workout.Workout
import java.time.LocalDate

class CreateTPWorkoutRequestDTO(
    var athleteId: String,
    var workoutDay: LocalDate,
    var workoutTypeValueId: Int,
    var title: String,
    var description: String?,
    var totalTime: Double?,
    var totalTimePlanned: Double?,
    var tssActual: Int?,
    var tssPlanned: Number?,
    var structure: String?,
) {
    var startTimePlanned: String? = null

    @JsonInclude(JsonInclude.Include.NON_NULL)
    var ifPlanned: Double? = null

    @JsonInclude(JsonInclude.Include.NON_NULL)
    var energyPlanned: Double? = null

    companion object {
        fun planWorkout(
            athleteId: String,
            workout: Workout,
            structureStr: String?,
        ): CreateTPWorkoutRequestDTO =
            CreateTPWorkoutRequestDTO(
                athleteId,
                workout.date ?: LocalDate.now(),
                TPTrainingTypeMapper.getByType(workout.details.type),
                workout.details.name,
                workout.details.externalData.toSimpleString(),
                null,
                workout.details.duration
                    ?.toMinutes()
                    ?.toDouble()
                    ?.div(60),
                null,
                workout.details.load,
                structureStr,
            )

        fun createActivity(
            athleteId: String,
            activity: Activity,
        ): CreateTPWorkoutRequestDTO {
            TODO("Not yet implemented")
        }
    }
}
