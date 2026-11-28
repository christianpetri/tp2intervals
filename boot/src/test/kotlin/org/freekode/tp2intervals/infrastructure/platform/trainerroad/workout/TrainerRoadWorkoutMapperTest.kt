package org.freekode.tp2intervals.infrastructure.platform.trainerroad.workout

import config.mock.ObjectMapperFactory
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.structure.SingleStep
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.ToIntervalsStructureConverter
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.CreateTPWorkoutRequestDTO
import org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.structure.ToTPStructureConverter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import kotlin.math.abs

class TrainerRoadWorkoutMapperTest {
    private val mapper = ObjectMapperFactory.objectMapper()
    private val details = mapper.readValue(
        """{"Id":"123","WorkoutName":"Sampled","WorkoutDescription":"Synthetic",
            "IsOutside":false,"Tss":40,"Duration":1}""",
        TrainerRoadWorkoutDetailsDTO::class.java,
    )

    private fun workout(values: List<Double>): TRWorkoutResponseDTO {
        val interval = TRWorkoutResponseDTO.IntervalsDataDTO(
            0.0, values.size.toDouble(), "Profile", false, false,
        )
        return TRWorkoutResponseDTO(TRWorkoutResponseDTO.TRWorkout(
            details,
            listOf(interval),
            values.mapIndexed { tick, value -> TRWorkoutResponseDTO.WorkoutDataDTO(tick.toDouble(), value) },
        ))
    }

    @Test
    fun `preserves both TrainerRoad TSS spellings in TrainingPeaks planned load`() {
        for (field in listOf("TSS", "Tss")) {
            val parsed = mapper.readValue(
                """{"Id":"123","WorkoutName":"Sampled","WorkoutDescription":"Synthetic",
                    "IsOutside":false,"$field":28,"Duration":60}""",
                TrainerRoadWorkoutDetailsDTO::class.java,
            )
            val workout = Workout(TrainerRoadWorkoutMapper().toWorkoutDetails(parsed, true), LocalDate.of(2026, 11, 28), null)
            val request = CreateTPWorkoutRequestDTO.planWorkout("athlete", workout, null)

            assertEquals(28, request.tssPlanned, field)
            assertEquals(28, mapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(request)["tssPlanned"].asInt(), field)
        }
    }

    @Test
    fun `preserves a non-linear profile in both destination formats`() {
        val values = listOf(50.0, 50.0, 54.0, 54.0, 50.0, 50.0)
        val structure = TrainerRoadWorkoutMapper().toWorkout(workout(values), true).structure!!
        val steps = structure.steps.map { it as SingleStep }

        assertEquals(listOf(50, 54, 50), steps.map { it.target.start })
        assertEquals(listOf(2L, 2L, 2L), steps.map { it.length.value })
        assertTrue(steps.all { it.target.isSingleValue() && !it.ramp })

        val icu = ToIntervalsStructureConverter(structure).toIntervalsStructureStr()
        assertEquals(3, icu.lines().size)
        assertTrue(icu.contains("2s 54%"))
        val tp = mapper.readTree(ToTPStructureConverter.toStructureString(mapper, structure))
        val blocks = tp["structure"]
        assertEquals(3, blocks.size())
        assertEquals(54, blocks[1]["steps"][0]["targets"][0]["minValue"].asInt())
        assertFalse(blocks[1]["steps"][0]["targets"][0].has("maxValue"))
    }

    @Test
    fun `bounds every sample in descending and rising segments`() {
        val values = listOf(60.0, 59.4, 58.2, 57.0, 58.0, 60.0, 62.0, 61.2)
        val steps = TrainerRoadWorkoutMapper().toWorkout(workout(values), true)
            .structure!!.steps.map { it as SingleStep }
        val converted = steps.flatMap { step -> List(step.length.value.toInt()) { step.target.start } }

        assertEquals(values.size, converted.size)
        values.zip(converted).forEach { (original, target) -> assertTrue(abs(original - target) <= 1.0) }
        assertTrue(steps.size > 1)
        assertTrue(steps.first().target.start > steps[1].target.start)
        assertTrue(steps.last().target.start > steps[1].target.start)
    }

    @Test
    fun `does not impose a Garmin step limit on destination workouts`() {
        val values = List(52) { if (it % 2 == 0) 50.0 else 54.0 }
        val structure = TrainerRoadWorkoutMapper().toWorkout(workout(values), true).structure!!

        assertEquals(52, structure.steps.size)
        assertEquals(52, ToIntervalsStructureConverter(structure).toIntervalsStructureStr().lines().size)
        val tp = mapper.readTree(ToTPStructureConverter.toStructureString(mapper, structure))
        assertEquals(52, tp["structure"].size())
    }

    @Test
    fun `rejects duplicate or invalid samples`() {
        val response = workout(listOf(50.0, 51.0))
        val duplicate = TRWorkoutResponseDTO(TRWorkoutResponseDTO.TRWorkout(
            details, response.workout.intervalData,
            listOf(TRWorkoutResponseDTO.WorkoutDataDTO(0.0, 50.0), TRWorkoutResponseDTO.WorkoutDataDTO(0.0, 51.0)),
        ))
        assertThrows(PlatformException::class.java) { TrainerRoadWorkoutMapper().toWorkout(duplicate, true) }
        assertThrows(PlatformException::class.java) { TrainerRoadWorkoutMapper().toWorkout(workout(listOf(Double.NaN)), true) }
    }
}
