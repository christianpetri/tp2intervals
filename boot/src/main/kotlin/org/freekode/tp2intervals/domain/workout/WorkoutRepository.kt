package org.freekode.tp2intervals.domain.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import java.time.LocalDate
import java.time.ZoneId

data class TrainerRoadReconciliationSource(
    val workouts: List<Workout>,
    val unidentifiedActivityDates: List<LocalDate>,
    val cancelledEventIds: Set<String> = emptySet(),
)

data class CopyOnceCalendarNote(
    val id: String,
    val date: LocalDate,
    val name: String,
    val description: String?,
    val externalId: String?,
)

data class CopyOnceDestinationEvent(
    val id: String,
    val name: String,
    val date: LocalDate,
    val externalId: String?,
    val description: String? = null,
)

interface WorkoutRepository {
    fun platform(): Platform

    fun calendarAccountId(): String = throw UnsupportedOperationException("Calendar account identity is not supported for ${platform()}")

    fun calendarTimeZone(): ZoneId = throw UnsupportedOperationException("Calendar timezone is not supported for ${platform()}")

    fun getWorkoutLocation(id: String): LocalDate? =
        throw UnsupportedOperationException("Calendar lookup by ID is not supported for ${platform()}")

    fun getCopyOnceNote(id: String): CopyOnceCalendarNote? =
        throw UnsupportedOperationException("Copy-once notes are not supported for ${platform()}")

    fun createCopyOnceNote(
        date: LocalDate,
        name: String,
        description: String,
        externalId: String,
    ): String = throw UnsupportedOperationException("Copy-once notes are not supported for ${platform()}")

    fun updateCopyOnceNote(
        id: String,
        date: LocalDate,
        description: String,
    ): Unit = throw UnsupportedOperationException("Copy-once notes are not supported for ${platform()}")

    fun createCopyOnceWorkout(
        sourcePlatform: Platform,
        workout: Workout,
    ): String = throw UnsupportedOperationException("Copy once is not supported for ${platform()}")

    fun appendCopyOnceMarker(
        workout: Workout,
        marker: CopyOnceMarker,
    ): Unit = throw UnsupportedOperationException("Copy-once records are not supported for ${platform()}")

    fun getWorkoutsFromCalendar(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout>

    fun getWorkoutsFromLibrary(libraryContainer: LibraryContainer): List<Workout>

    fun getWorkoutFromLibrary(externalData: ExternalData): Workout

    fun findWorkoutsFromLibraryByName(name: String): List<WorkoutDetails>

    fun saveWorkoutsToCalendar(workouts: List<Workout>)

    fun saveTrainerRoadWorkoutsToCalendar(workouts: List<Workout>): Unit =
        throw UnsupportedOperationException("Saving TrainerRoad workouts is not supported for ${platform()}")

    fun saveSyncedWorkouts(
        sourcePlatform: Platform,
        workouts: List<Workout>,
    ) {
        if (sourcePlatform == Platform.TRAINER_ROAD) {
            saveTrainerRoadWorkoutsToCalendar(workouts)
        } else {
            saveWorkoutsToCalendar(workouts)
        }
    }

    fun validateSyncedWorkouts(
        sourcePlatform: Platform,
        workouts: List<Workout>,
    ): Unit = throw UnsupportedOperationException("Validating synced workouts is not supported for ${platform()}")

    fun validateSyncedUpdates(
        sourcePlatform: Platform,
        updates: List<Pair<Workout, Workout>>,
    ) {
        if (updates.isNotEmpty()) {
            throw UnsupportedOperationException("Validating synced updates is not supported for ${platform()}")
        }
    }

    fun hasExplicitTrainerRoadId(workout: Workout): Boolean = false

    fun hasExplicitSyncId(
        workout: Workout,
        sourcePlatform: Platform,
    ): Boolean = sourcePlatform == Platform.TRAINER_ROAD && hasExplicitTrainerRoadId(workout)

    fun isTrainerRoadWorkoutUpToDate(
        source: Workout,
        target: Workout,
    ): Boolean = throw UnsupportedOperationException("Comparing TrainerRoad workouts is not supported for ${platform()}")

    fun isSyncedWorkoutUpToDate(
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ): Boolean = sourcePlatform == Platform.TRAINER_ROAD && isTrainerRoadWorkoutUpToDate(source, target)

    fun getWorkoutsForReconciliation(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout> = throw UnsupportedOperationException("Calendar reconciliation is not supported for ${platform()}")

    fun getCopyOnceDestinationEvents(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<CopyOnceDestinationEvent> =
        getWorkoutsForReconciliation(startDate, endDate).mapNotNull { workout ->
            val id = workout.details.externalData.intervalsId ?: return@mapNotNull null
            val date = workout.date ?: return@mapNotNull null
            CopyOnceDestinationEvent(id, workout.details.name, date, workout.intervalsExternalId, workout.details.description)
        }

    fun getOtherWorkoutsForReconciliation(
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Workout> = emptyList()

    fun getWorkoutsForReconciliationSource(
        startDate: LocalDate,
        endDate: LocalDate,
        types: List<TrainingType>,
    ): List<Workout> = getWorkoutsForReconciliation(startDate, endDate)

    fun getTrainerRoadReconciliationSource(
        startDate: LocalDate,
        endDate: LocalDate,
    ): TrainerRoadReconciliationSource =
        throw UnsupportedOperationException("TrainerRoad reconciliation is not supported for ${platform()}")

    fun getCalendarFeedReconciliationSource(
        startDate: LocalDate,
        endDate: LocalDate,
        zone: ZoneId,
    ): TrainerRoadReconciliationSource =
        throw UnsupportedOperationException("Calendar feed reconciliation is not supported for ${platform()}")

    fun deleteSyncedWorkout(workout: Workout): Unit =
        throw UnsupportedOperationException("Deleting synced workouts is not supported for ${platform()}")

    fun deleteSyncedWorkout(
        workout: Workout,
        sourcePlatform: Platform,
    ) {
        if (sourcePlatform == Platform.TRAINER_ROAD) {
            deleteSyncedWorkout(workout)
        } else {
            throw UnsupportedOperationException("Deleting ${sourcePlatform.title}-synced workouts is not supported for ${platform()}")
        }
    }

    fun updateSyncedWorkout(
        source: Workout,
        target: Workout,
    ): Unit = throw UnsupportedOperationException("Updating synced workouts is not supported for ${platform()}")

    fun updateSyncedWorkout(
        source: Workout,
        target: Workout,
        sourcePlatform: Platform,
    ) {
        if (sourcePlatform == Platform.TRAINER_ROAD) {
            updateSyncedWorkout(source, target)
        } else {
            throw UnsupportedOperationException("Updating ${sourcePlatform.title}-synced workouts is not supported for ${platform()}")
        }
    }

    fun saveWorkoutsToLibrary(
        libraryContainer: LibraryContainer,
        workouts: List<Workout>,
    )

    fun deleteWorkoutsFromCalendar(
        startDate: LocalDate,
        endDate: LocalDate,
    )
}
