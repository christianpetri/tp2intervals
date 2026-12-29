package org.freekode.tp2intervals.infrastructure.platform.trainerroad.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.config.AppConfigurationRepository
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadCalendarConnectionService
import org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration.TrainerRoadCalendarFeedParser
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.ZoneId

@Repository
class TrainerRoadCalendarWorkoutRepository(
    private val configuration: AppConfigurationRepository,
) : WorkoutRepository {
    private val connection = TrainerRoadCalendarConnectionService()
    private val parser = TrainerRoadCalendarFeedParser()

    override fun platform() = Platform.TRAINER_ROAD_CALENDAR

    override fun calendarAccountId(): String = parser.calendarIdentity(connection.calendarCode(calendarInput()))

    override fun getCalendarFeedReconciliationSource(
        startDate: LocalDate,
        endDate: LocalDate,
        zone: ZoneId,
    ) = calendarInput().let { input ->
        parser.parse(connection.read(input), connection.calendarCode(input), startDate, endDate, zone)
    }

    override fun getWorkoutsFromCalendar(
        startDate: LocalDate,
        endDate: LocalDate,
    ) = getCalendarFeedReconciliationSource(startDate, endDate, ZoneId.systemDefault()).workouts

    override fun getWorkoutsFromLibrary(libraryContainer: LibraryContainer): List<Workout> = unsupported()

    override fun getWorkoutFromLibrary(externalData: ExternalData): Workout = unsupported()

    override fun findWorkoutsFromLibraryByName(name: String): List<WorkoutDetails> = unsupported()

    override fun saveWorkoutsToCalendar(workouts: List<Workout>) = unsupported()

    override fun saveWorkoutsToLibrary(
        libraryContainer: LibraryContainer,
        workouts: List<Workout>,
    ) = unsupported()

    override fun deleteWorkoutsFromCalendar(
        startDate: LocalDate,
        endDate: LocalDate,
    ) = unsupported()

    private fun unsupported(): Nothing =
        throw PlatformException(Platform.TRAINER_ROAD, "This operation is not supported for the TrainerRoad calendar feed.")

    private fun calendarInput(): String =
        configuration.getConfiguration("trainer-road.calendar-feed")?.takeIf { it.isNotBlank() }
            ?: throw PlatformException(Platform.TRAINER_ROAD, "Configure the TrainerRoad calendar feed before syncing.")
}
