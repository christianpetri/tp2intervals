package org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.workout.structure

import config.mock.ObjectMapperFactory
import org.freekode.tp2intervals.domain.workout.structure.SingleStep
import org.freekode.tp2intervals.domain.workout.structure.StepLength
import org.freekode.tp2intervals.domain.workout.structure.StepTarget
import org.freekode.tp2intervals.domain.workout.structure.WorkoutStructure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ToTPStructureConverterTest {
    @Test
    fun `descending targets are serialized as ordered ranges`() {
        val mapper = ObjectMapperFactory.objectMapper()
        val structure = WorkoutStructure(
            WorkoutStructure.TargetUnit.FTP_PERCENTAGE,
            listOf(
                SingleStep("Cooldown", StepLength.seconds(300), StepTarget(40, 30), null, false),
                SingleStep("Climb", StepLength.seconds(60), StepTarget(50, 60), null, false),
            ),
        )

        val result = mapper.readTree(ToTPStructureConverter.toStructureString(mapper, structure))
        val cooldown = result["structure"][0]["steps"][0]["targets"][0]
        val climb = result["structure"][1]["steps"][0]["targets"][0]
        assertEquals(30, cooldown["minValue"].asInt())
        assertEquals(40, cooldown["maxValue"].asInt())
        assertEquals(50, climb["minValue"].asInt())
        assertEquals(60, climb["maxValue"].asInt())
    }
}
