package org.freekode.tp2intervals.infrastructure.platform.trainerroad.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.structure.*
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.slf4j.LoggerFactory
import java.time.Duration
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

class TrainerRoadWorkoutMapper {
    private val log = LoggerFactory.getLogger(javaClass)

    fun toWorkout(trWorkoutResponseDTO: TRWorkoutResponseDTO, removeHtmlTags: Boolean): Workout {
        val trWorkout: TRWorkoutResponseDTO.TRWorkout = trWorkoutResponseDTO.workout
        val steps = convertSteps(trWorkout.intervalData, trWorkout.workoutData)
        return Workout(
            toWorkoutDetails(trWorkout.details, removeHtmlTags),
            null,
            if (steps.isEmpty()) null else
                WorkoutStructure(WorkoutStructure.TargetUnit.FTP_PERCENTAGE, steps),
        )
    }

    fun toWorkoutDetails(detailsDTO: TrainerRoadWorkoutDetailsDTO, removeHtmlTags: Boolean): WorkoutDetails {
        return WorkoutDetails(
            if (detailsDTO.isOutside) TrainingType.BIKE else TrainingType.VIRTUAL_BIKE,
            detailsDTO.workoutName,
            getDescription(detailsDTO, removeHtmlTags),
            Duration.ofMinutes(detailsDTO.duration.toLong()),
            detailsDTO.tss,
            ExternalData.empty().withTrainerRoad(detailsDTO.id)
        )
    }

    private fun convertSteps(
        intervals: List<TRWorkoutResponseDTO.IntervalsDataDTO>,
        workoutData: List<TRWorkoutResponseDTO.WorkoutDataDTO>,
    ): List<WorkoutStep> {
        val steps = mutableListOf<WorkoutStep>()
        val samples = workoutData.associateBy { it.tick }
        if (samples.size != workoutData.size) {
            throw PlatformException(Platform.TRAINER_ROAD, "TrainerRoad workout has duplicate power sample times")
        }
        if (workoutData.isEmpty() && intervals.any { it.name != "Workout" }) {
            log.warn("TrainerRoad workout has no power samples; interval targets cannot preserve the original power profile")
        }

        for (interval in intervals) {
            if (interval.name == "Workout") {
                continue
            }
            if (workoutData.isNotEmpty()) {
                steps.addAll(convertSampledInterval(interval, samples))
                continue
            }
            val stepLength = StepLength.seconds((interval.end - interval.start).toLong())
            val ftpPercent = interval.startTarget?.firstOrNull()?.roundToInt()
                ?: interval.startTargetPowerPercent?.toInt()
                ?: throw PlatformException(
                    Platform.TRAINER_ROAD,
                    "TrainerRoad interval '${interval.name}' has no power target; cannot copy workout",
                )
            val ftpEndPercent = interval.startTarget?.getOrNull(1)?.roundToInt()
                ?: interval.endTargetPowerPercent?.toInt()
                ?: ftpPercent

            val name = if (interval.name == "Fake") "Step" else interval.name

            val singleStep =
                SingleStep(name, stepLength, StepTarget(ftpPercent, ftpEndPercent), null, false)
            steps.add(singleStep)
        }
        return steps
    }

    private fun convertSampledInterval(
        interval: TRWorkoutResponseDTO.IntervalsDataDTO,
        samples: Map<Double, TRWorkoutResponseDTO.WorkoutDataDTO>,
    ): List<SingleStep> {
        val start = interval.start.toLong()
        val end = interval.end.toLong()
        if (!interval.start.isFinite() || !interval.end.isFinite() ||
            start.toDouble() != interval.start || end.toDouble() != interval.end || end <= start) {
            throw PlatformException(Platform.TRAINER_ROAD, "TrainerRoad interval '${interval.name}' has an invalid duration")
        }
        val name = if (interval.name == "Fake") "Step" else interval.name
        val steps = mutableListOf<SingleStep>()
        var segmentStart = start
        var minimum = Double.POSITIVE_INFINITY
        var maximum = Double.NEGATIVE_INFINITY

        fun addSegment(endTick: Long) {
            val target = ((minimum + maximum) / 2).roundToInt()
            steps.add(SingleStep(name, StepLength.seconds(endTick - segmentStart), StepTarget(target, target), null, false))
        }

        for (tick in start until end) {
            val value = samples[tick.toDouble()]?.ftpPercent
                ?: throw PlatformException(
                    Platform.TRAINER_ROAD,
                    "TrainerRoad interval '${interval.name}' is missing power samples; cannot preserve its profile",
                )
            if (!value.isFinite() || value < 0 || value > Int.MAX_VALUE - 1.0) {
                throw PlatformException(Platform.TRAINER_ROAD, "TrainerRoad interval '${interval.name}' has an invalid power sample")
            }
            val nextMin = minOf(minimum, value)
            val nextMax = maxOf(maximum, value)
            if (ceil(nextMax - 1.0) > floor(nextMin + 1.0)) {
                addSegment(tick)
                segmentStart = tick
                minimum = value
                maximum = value
            } else {
                minimum = nextMin
                maximum = nextMax
            }
        }
        addSegment(end)
        return steps
    }

    private fun getDescription(details: TrainerRoadWorkoutDetailsDTO, removeHtmlTags: Boolean): String {
        val sections = mutableListOf(formatDescription(details.workoutDescription, removeHtmlTags))
        details.goalDescription?.takeIf { it.isNotBlank() }?.let {
            sections += "Goal: ${formatDescription(it, removeHtmlTags)}"
        }
        val metadata = mutableListOf<String>()
        details.zones.firstOrNull()?.description?.takeIf { it.isNotBlank() }?.let { metadata += "Zone: $it" }
        details.profileName?.takeIf { it.isNotBlank() }?.let { metadata += "Profile: $it" }
        details.workoutDifficultyRating?.let { metadata += "Difficulty: $it" }
        details.workoutLevel?.let { metadata += "Workout level: ${formatDecimal(it)}" }
        details.progression?.text?.takeIf { it.isNotBlank() }?.let { progression ->
            val level = details.levels.firstOrNull { it.isPrimary == true }?.level ?: details.progressionLevel
            metadata += "Progression: $progression${level?.let { " ${formatDecimal(it)}" }.orEmpty()}"
        }
        if (metadata.isNotEmpty()) sections += metadata.joinToString(" | ")
        return sections.joinToString("\n\n").trim()
    }

    private fun formatDescription(description: String, removeHtmlTags: Boolean): String =
        if (removeHtmlTags) {
            description
                .replace("<[^>]*>".toRegex(), " ")
                .replace("&amp;", "&")
                .replace("&nbsp;", " ")
                .replace("\\s+".toRegex(), " ")
        } else {
            description
        }.trim()

    private fun formatDecimal(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString() else String.format("%.2f", value)
}
