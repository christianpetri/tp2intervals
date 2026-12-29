package org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.Signature
import org.freekode.tp2intervals.infrastructure.utils.Date
import java.time.LocalDate

class ToIntervalsWorkoutConverter {
    private val unwantedStepRegex = "^[-*]".toRegex(RegexOption.MULTILINE)

    fun createWorkoutRequestDTO(
        libraryContainer: LibraryContainer,
        workout: Workout,
    ): CreateWorkoutRequestDTO {
        val workoutString = getWorkoutString(workout)
        var description = getDescription(workout, workoutString)
        val name: String
        if (workout.details.name.length > 80) {
            name = workout.details.name
                .substring(0, 76)
                .trim() + "..."
            description = "Name: ${workout.details.name}\n" + description
        } else {
            name = workout.details.name
        }
        validateTrainerRoadMarker(workout, description)
        val request =
            CreateWorkoutRequestDTO(
                libraryContainer.externalData.intervalsId.toString(),
                Date.daysDiff(libraryContainer.startDate, workout.date ?: LocalDate.now()),
                IntervalsTrainingTypeMapper.getByTrainingType(workout.details.type),
                name,
                workout.details.duration?.seconds,
                workout.details.load,
                description,
                null,
            )
        return request
    }

    fun createEventRequestDTO(
        workout: Workout,
        externalId: String? = null,
    ): CreateEventRequestDTO {
        val workoutString = getWorkoutString(workout)
        val externalData = workout.details.externalData.copy(intervalsId = null)
        val description = getDescription(workout, workoutString, externalData)
        validateTrainerRoadMarker(workout.copy(details = workout.details.copy(externalData = externalData)), description)
        return CreateEventRequestDTO(
            if (workout.startTime != null) {
                Date.toIsoLocalDateTime(workout.date ?: LocalDate.now(), workout.startTime)
            } else {
                Date.toIsoLocalDateTime(workout.date ?: LocalDate.now())
            },
            workout.details.name,
            IntervalsTrainingTypeMapper.getByTrainingType(workout.details.type),
            "WORKOUT",
            description,
            externalId,
            workout.details.duration
                ?.seconds
                .takeIf { externalData.trainerRoadCalendarId != null },
            workout.details.load.takeIf { externalData.trainerRoadCalendarId != null },
        )
    }

    private fun getDescription(
        workout: Workout,
        workoutString: String?,
        externalData: ExternalData = workout.details.externalData,
    ): String {
        var description =
            descriptionWithoutExistingMarker(workout)
                .replace(unwantedStepRegex, "`-")
                .let { "$it\n- - - -\n${Signature.description}" }
        description +=
            workoutString
                ?.let { "\n\n- - - -\n$it" }
                .orEmpty()
        description += "\n\n${externalData.toSimpleString()}"
        return description
    }

    private fun descriptionWithoutExistingMarker(workout: Workout): String {
        val description = workout.details.description.orEmpty()
        return workout.details.externalData.descriptionWithoutMetadata(description) ?: rejectExternalDataMarker()
    }

    private fun validateTrainerRoadMarker(
        workout: Workout,
        description: String,
    ) {
        listOf(Platform.TRAINING_PEAKS, Platform.INTERVALS, Platform.TRAINER_ROAD, Platform.TRAINER_ROAD_CALENDAR).forEach { platform ->
            val id = workout.details.externalData.idFor(platform)
            val describedIds = ExternalData.idsInDescription(platform, description)
            val markerIsClear =
                if (platform == Platform.TRAINER_ROAD) {
                    workout.details.externalData.hasClearTrainerRoadId(description)
                } else {
                    workout.details.externalData.hasClearId(platform, description)
                }
            if ((id != null && !markerIsClear) ||
                describedIds.any { it != id }
            ) {
                throw PlatformException(
                    Platform.INTERVALS,
                    "Cannot sync a workout whose description conflicts with the ${platform.title} ID marker",
                )
            }
        }
    }

    private fun rejectExternalDataMarker(): Nothing =
        throw PlatformException(Platform.INTERVALS, "Cannot sync a workout whose description conflicts with its external ID markers")

    private fun getWorkoutString(workout: Workout) =
        if (workout.structure != null) {
            ToIntervalsStructureConverter(workout.structure).toIntervalsStructureStr()
        } else {
            null
        }
}
