package org.freekode.tp2intervals.app.workout

import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.SchedulerTimeZone
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class TrainerRoadCalendarSyncTest {
    private val today = LocalDate.now()

    @Test
    fun `updates only marked calendar copies and flags unverified removals at both destinations`() {
        for (destination in listOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)) {
            val source = mock(WorkoutRepository::class.java)
            val target = mock(WorkoutRepository::class.java)
            `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD_CALENDAR)
            `when`(target.platform()).thenReturn(destination)
            val ride = workout("known")
            val match = target(workout("known"), destination, "1")
            val stale = target(workout("stale"), destination, "2")
            `when`(source.getCalendarFeedReconciliationSource(today, today, ZoneId.systemDefault()))
                .thenReturn(TrainerRoadReconciliationSource(listOf(ride), emptyList()))
            `when`(target.getWorkoutsForReconciliation(today, today)).thenReturn(listOf(match, stale))
            `when`(target.getOtherWorkoutsForReconciliation(today, today)).thenReturn(emptyList())
            `when`(target.hasExplicitSyncId(match, Platform.TRAINER_ROAD_CALENDAR)).thenReturn(true)
            `when`(target.hasExplicitSyncId(stale, Platform.TRAINER_ROAD_CALENDAR)).thenReturn(true)
            val service = WorkoutService(listOf(source, target), emptyList())
            val request = request(destination)

            val preview = service.previewTrainerRoadSync(request)
            assertEquals(1, preview.updated)
            assertEquals(0, preview.removed)
            assertEquals(SkippedSyncReason.UNVERIFIED_SOURCE_DELETION, preview.skippedWorkouts.single().reason)
            val result =
                service.copyWorkoutsC2C(
                    request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = emptyList()),
                )
            assertEquals(1, result.updated)
            verify(target).updateSyncedWorkout(ride.withStartTime(LocalTime.of(19, 0)), match, Platform.TRAINER_ROAD_CALENDAR)
            verify(target, never()).deleteSyncedWorkout(stale, Platform.TRAINER_ROAD_CALENDAR)
        }
    }

    @Test
    fun `refuses non-mirror and non-today feed requests`() {
        val service = WorkoutService(emptyList(), emptyList())
        val request = request(Platform.TRAINING_PEAKS)
        assertThrows(PlatformException::class.java) {
            service.validateCalendarRequest(request.copy(trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING))
        }
        assertThrows(PlatformException::class.java) {
            service.validateCalendarRequest(request.copy(startDate = today.plusDays(1), endDate = today.plusDays(1)))
        }
    }

    @Test
    fun `manual feed date uses the scheduler timezone and only supported destinations`() {
        val timezone = mock(SchedulerTimeZone::class.java)
        val target = Platform.INTERVALS
        val scheduledRequest =
            C2CTodayScheduledRequest(
                emptyList(),
                true,
                Platform.TRAINER_ROAD_CALENDAR,
                target,
            )
        val zone = ZoneId.of("Pacific/Kiritimati")
        `when`(timezone.resolve(scheduledRequest)).thenReturn(zone)
        val service = WorkoutService(emptyList(), emptyList(), schedulerTimeZone = timezone)

        assertEquals(LocalDate.now(zone), service.calendarFeedToday(target))
        verify(timezone).resolve(scheduledRequest)
        assertThrows(PlatformException::class.java) {
            service.calendarFeedToday(Platform.TRAINER_ROAD)
        }
    }

    @Test
    fun `explicit time wins over default and missing time stays unset at both destinations`() {
        for (destination in listOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)) {
            for ((feedTime, defaultTime) in listOf(LocalTime.of(8, 30) to "19:00", null to null)) {
                val source = mock(WorkoutRepository::class.java)
                val target = mock(WorkoutRepository::class.java)
                `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD_CALENDAR)
                `when`(target.platform()).thenReturn(destination)
                val ride = workout("known").withStartTime(feedTime)
                val match = target(workout("known"), destination, "1")
                `when`(source.getCalendarFeedReconciliationSource(today, today, ZoneId.systemDefault()))
                    .thenReturn(TrainerRoadReconciliationSource(listOf(ride), emptyList()))
                `when`(target.getWorkoutsForReconciliation(today, today)).thenReturn(listOf(match))
                `when`(target.getOtherWorkoutsForReconciliation(today, today)).thenReturn(emptyList())
                `when`(target.hasExplicitSyncId(match, Platform.TRAINER_ROAD_CALENDAR)).thenReturn(true)
                val service = WorkoutService(listOf(source, target), emptyList())
                val request = request(destination).copy(defaultStartTime = defaultTime)
                val preview = service.previewTrainerRoadSync(request)
                service.copyWorkoutsC2C(
                    request.copy(
                        expectedActions = preview.previewActions,
                        expectedUnidentifiedActivityDates = emptyList(),
                    ),
                )
                verify(target).updateSyncedWorkout(ride, match, Platform.TRAINER_ROAD_CALENDAR)
            }
        }
    }

    @Test
    fun `explicit cancellation removes only an unprotected uniquely marked copy`() {
        for (destination in listOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)) {
            val source = mock(WorkoutRepository::class.java)
            val target = mock(WorkoutRepository::class.java)
            `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD_CALENDAR)
            `when`(target.platform()).thenReturn(destination)
            val cancelled = target(workout("cancelled"), destination, "1")
            val protected = target(workout("protected"), destination, "2").copy(protectedFromTrainerRoadSync = true)
            `when`(source.getCalendarFeedReconciliationSource(today, today, ZoneId.systemDefault()))
                .thenReturn(TrainerRoadReconciliationSource(emptyList(), emptyList(), setOf("cancelled", "protected")))
            `when`(target.getWorkoutsForReconciliation(today, today)).thenReturn(listOf(cancelled, protected))
            `when`(target.getOtherWorkoutsForReconciliation(today, today)).thenReturn(emptyList())
            `when`(target.hasExplicitSyncId(cancelled, Platform.TRAINER_ROAD_CALENDAR)).thenReturn(true)
            val service = WorkoutService(listOf(source, target), emptyList())
            val preview = service.previewTrainerRoadSync(request(destination))
            assertEquals(1, preview.removed)
            service.copyWorkoutsC2C(
                request(destination).copy(
                    expectedActions = preview.previewActions,
                    expectedUnidentifiedActivityDates = emptyList(),
                ),
            )
            verify(target).deleteSyncedWorkout(cancelled, Platform.TRAINER_ROAD_CALENDAR)
            verify(target, never()).deleteSyncedWorkout(protected, Platform.TRAINER_ROAD_CALENDAR)
        }
    }

    private fun request(destination: Platform) =
        CopyFromCalendarToCalendarRequest(
            today,
            today,
            listOf(TrainingType.BIKE),
            true,
            Platform.TRAINER_ROAD_CALENDAR,
            destination,
            defaultStartTime = "19:00",
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
            allowStaleRemoval = true,
        )

    private fun workout(id: String) =
        Workout(
            WorkoutDetails(
                TrainingType.BIKE,
                "Ride (from calendar)",
                "TSS 40",
                Duration.ofHours(1),
                40,
                ExternalData.empty().withTrainerRoadCalendar(id),
            ),
            today,
            null,
        )

    private fun target(
        workout: Workout,
        destination: Platform,
        id: String,
    ): Workout {
        val data =
            if (destination == Platform.INTERVALS) {
                workout.details.externalData.withIntervals(id)
            } else {
                workout.details.externalData.withTrainingPeaks(id)
            }
        return workout.copy(
            details = workout.details.copy(externalData = data, description = data.toSimpleString()),
            intervalsExternalId = if (destination == Platform.INTERVALS) "tp2i:v1:trcal:${data.trainerRoadCalendarId}" else null,
        )
    }
}
