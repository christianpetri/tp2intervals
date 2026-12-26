package org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.structure

import org.freekode.tp2intervals.domain.workout.structure.MultiStep
import org.freekode.tp2intervals.domain.workout.structure.SingleStep
import org.freekode.tp2intervals.domain.workout.structure.StepLength
import org.freekode.tp2intervals.domain.workout.structure.StepTarget
import org.freekode.tp2intervals.domain.workout.structure.WorkoutStep
import org.freekode.tp2intervals.domain.workout.structure.WorkoutStructure
import tools.jackson.databind.json.JsonMapper

class ToTPStructureConverter(
    private val objectMapper: JsonMapper,
    private val structure: WorkoutStructure,
) {
    companion object {
        fun toStructureString(
            objectMapper: JsonMapper,
            structure: WorkoutStructure,
        ) = ToTPStructureConverter(objectMapper, structure).toTPStructureStr()
    }

    fun toTPStructureStr(): String {
        val structure = mapToWorkoutStructure(structure.steps)
        return objectMapper.writeValueAsString(structure)
    }

    private fun mapToWorkoutStructure(steps: List<WorkoutStep>): TPWorkoutStructureDTO {
        val stepDTOs = steps.map { mapToStructureStep(it) }

        val distanceBased = isDistanceBased(steps)

        return TPWorkoutStructureDTO(
            stepDTOs,
            if (distanceBased) "distance" else "duration",
            TPTargetMapper.getByTargetUnit(structure.target),
            if (distanceBased) "meter" else null,
        )
    }

    private fun isDistanceBased(steps: List<WorkoutStep>): Boolean {
        for (step in steps) {
            if (!step.isSingleStep()) {
                val distanceBased = isDistanceBased((step as MultiStep).steps)
                if (distanceBased) {
                    return true
                }
                continue
            }
            if ((step as SingleStep).length.unit == StepLength.LengthUnit.METERS) {
                return true
            }
        }
        return false
    }

    private fun mapToStructureStep(workoutStep: WorkoutStep): TPStructureStepDTO =
        if (workoutStep.isSingleStep()) {
            val singleStep = workoutStep as SingleStep
            if (singleStep.ramp) {
                mapMultiStep(workoutStep.convertRampToMultiStep())
            } else {
                mapSingleStep(singleStep)
            }
        } else {
            mapMultiStep(workoutStep as MultiStep)
        }

    private fun mapSingleStep(singleStep: SingleStep): TPStructureStepDTO = TPStructureStepDTO.singleStep(mapToStepDTO(singleStep))

    private fun mapMultiStep(workoutStep: MultiStep): TPStructureStepDTO {
        val stepDTOs = workoutStep.steps.map { mapToStepDTO(it) }
        return TPStructureStepDTO.multiStep(workoutStep.repetitions, stepDTOs)
    }

    private fun mapToStepDTO(workoutStep: SingleStep): TPStepDTO {
        val mainTarget = toMainTarget(workoutStep.target)
        val cadenceTarget = workoutStep.cadence?.let { TPTargetDTO.cadenceTarget(it.start, it.end) }
        val targetList = mutableListOf(mainTarget, cadenceTarget).filterNotNull()

        return TPStepDTO(
            workoutStep.name,
            TPLengthDTO.fromStepLength(workoutStep.length),
            targetList,
        )
    }

    private fun toMainTarget(target: StepTarget) =
        if (target.isSingleValue()) {
            TPTargetDTO.mainTarget(target.start)
        } else {
            TPTargetDTO.mainTarget(minOf(target.start, target.end), maxOf(target.start, target.end))
        }
}
