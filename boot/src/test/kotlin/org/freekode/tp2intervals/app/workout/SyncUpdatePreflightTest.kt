package org.freekode.tp2intervals.app.workout

import config.mock.ObjectMapperFactory
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.IntervalsApiClient
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfiguration
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration.IntervalsConfigurationRepository
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsEventDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsEventIdentityDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsWorkoutRepository
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import java.time.LocalDate
import java.time.LocalDateTime

class SyncUpdatePreflightTest {
    @Test
    fun `structured target rejects a mixed batch before any Intervals writes`() {
        for (origin in listOf(Platform.TRAINER_ROAD, Platform.TRAINING_PEAKS)) {
            val date = LocalDate.of(2026, 11, 23)
            val field = if (origin == Platform.TRAINER_ROAD) "trainerRoadId" else "trainingPeaksId"
            fun source(id: String) = Workout(
                WorkoutDetails(TrainingType.BIKE, "Changed", "Description", null, null,
                    if (origin == Platform.TRAINER_ROAD) ExternalData.empty().withTrainerRoad(id)
                    else ExternalData.empty().withTrainingPeaks(id)),
                date, null,
            )
            val sources = listOf(source("1"), source("2"))
            val marker = "//////////\n$field=1"
            val api = mock(IntervalsApiClient::class.java)
            val config = mock(IntervalsConfigurationRepository::class.java)
            `when`(config.getConfiguration()).thenReturn(IntervalsConfiguration("key", "athlete", 0f, 0f, 0f))
            val identity = IntervalsEventIdentityDTO(
                42, "Old", marker, LocalDateTime.of(2026, 11, 23, 18, 30), "WORKOUT", "Ride",
            )
            val resolved = ObjectMapperFactory.objectMapper().readValue(
                """{"id":42,"name":"Old","description":"//////////\n$field=1","start_date_local":"2026-11-23T18:30:00","category":"WORKOUT","type":"Ride","workout_doc":{"target":"POWER","steps":[{"duration":60}]}}""",
                IntervalsEventDTO::class.java,
            )
            `when`(api.getEventsForReconciliation("athlete", date.toString(), date.toString())).thenReturn(listOf(identity))
            `when`(api.getEvents("athlete", date.toString(), date.toString(), 0f, 0f, 0f)).thenReturn(listOf(resolved))
            val sourceRepository = mock(WorkoutRepository::class.java)
            `when`(sourceRepository.platform()).thenReturn(origin)
            if (origin == Platform.TRAINER_ROAD) {
                `when`(sourceRepository.getTrainerRoadReconciliationSource(date, date))
                    .thenReturn(TrainerRoadReconciliationSource(sources, emptyList()))
            } else {
                `when`(sourceRepository.getWorkoutsForReconciliation(date, date)).thenReturn(sources)
            }
            val service = WorkoutService(listOf(sourceRepository, IntervalsWorkoutRepository(api, config)), emptyList())
            val request = CopyFromCalendarToCalendarRequest(
                date, date, listOf(TrainingType.BIKE), true, origin, Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
            )

            assertThrows(PlatformException::class.java) { service.previewTrainerRoadSync(request) }
            assertThrows(PlatformException::class.java) { service.copyWorkoutsC2C(request) }
            assertFalse(mockingDetails(api).invocations.any { it.method.name in setOf("createEvent", "updateEvent") })
        }
    }
}
