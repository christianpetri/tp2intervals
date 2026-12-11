package org.freekode.tp2intervals.domain

import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

class ExternalDataTest {
    @Test
    fun `preserves and validates TrainerRoad occurrence metadata`() {
        val data = ExternalData.empty().withTrainerRoadActivity("event-1")
        val description = "Workout\n${data.toSimpleString()}"
        Assertions.assertEquals(data, ExternalData.empty().fromSimpleString(description))
        Assertions.assertTrue(data.hasClearTrainerRoadActivityId(description))
        Assertions.assertEquals("Workout\n\n", data.descriptionWithoutMetadata(description))
        Assertions.assertNull(data.descriptionWithoutMetadata("$description\ntrainerRoadActivityId=other"))
    }

    @Test
    fun `removes generated multi-id metadata without discarding following text`() {
        val data = ExternalData.empty().withTrainingPeaks("222").withTrainerRoad("333")
        val description = "Workout\n${data.toSimpleString()}\nAdditional text"

        Assertions.assertEquals("Workout\n\nAdditional text", data.descriptionWithoutMetadata(description))
        val legacyDescription = "Workout\n${data.toLegacySimpleString()}\nAdditional text"
        Assertions.assertEquals("Workout\n                \nAdditional text", data.descriptionWithoutMetadata(legacyDescription))
        val indentedCrlf = "Workout\r\n//////////\r\n  trainingPeaksId=222\r\n\ttrainerRoadId=333\r\nMore"
        Assertions.assertEquals("Workout\r\n\nMore", data.descriptionWithoutMetadata(indentedCrlf))
        Assertions.assertEquals(data, ExternalData.empty().fromSimpleString(indentedCrlf))
        Assertions.assertNull(data.descriptionWithoutMetadata("$description\ntrainerRoadId=444"))
    }

    @Test
    fun `formats metadata without indentation for one or multiple identifiers`() {
        val data = ExternalData.empty().withTrainingPeaks("222").withIntervals("111").withTrainerRoad("333")
        Assertions.assertEquals("//////////\ntrainingPeaksId=222\nintervalsId=111\ntrainerRoadId=333", data.toSimpleString())
        val oneId = ExternalData.empty().withTrainerRoad("333")
        Assertions.assertEquals("//////////\ntrainerRoadId=333", oneId.toSimpleString())
        Assertions.assertEquals(oneId.toLegacySimpleString(), oneId.toSimpleString())
        Assertions.assertEquals(ExternalData.empty().toLegacySimpleString(), ExternalData.empty().toSimpleString())
        Assertions.assertEquals(data, ExternalData.empty().fromSimpleString(data.toSimpleString()))
    }

    @Test
    fun `checks explicit markers for each sync platform`() {
        val trainingPeaks = ExternalData.empty().withTrainingPeaks("tp-1")
        val intervals = ExternalData.empty().withIntervals("icu-1")
        val tpDescription = "Description\n//////////\ntrainingPeaksId=tp-1"
        val intervalsDescription = "Description\n//////////\nintervalsId=icu-1"

        Assertions.assertTrue(trainingPeaks.hasClearId(Platform.TRAINING_PEAKS, tpDescription))
        Assertions.assertTrue(intervals.hasClearId(Platform.INTERVALS, intervalsDescription))
        Assertions.assertFalse(trainingPeaks.hasClearId(Platform.TRAINING_PEAKS, "$tpDescription\ntrainingPeaksId=tp-1"))
        Assertions.assertFalse(trainingPeaks.hasClearId(Platform.TRAINING_PEAKS, tpDescription.replace("tp-1", "other")))
    }

    @Test
    fun `should parse external data`() {
        // given
        val string = "//////////\nintervalsId=111\ntrainingPeaksId=222\ntrainerRoadId=333"

        // when
        var data = ExternalData(null, null, null)
        data = data.fromSimpleString(string)

        // then
        Assertions.assertNotNull(data)
        Assertions.assertEquals("111", data.intervalsId)
        Assertions.assertEquals("222", data.trainingPeaksId)
        Assertions.assertEquals("333", data.trainerRoadId)
    }

    @Test
    fun `parses identifiers in CRLF metadata`() {
        val data = ExternalData.empty().fromSimpleString("//////////\r\ntrainerRoadId=333\r\ntrainingPeaksId=222")

        Assertions.assertEquals("333", data.trainerRoadId)
        Assertions.assertEquals("222", data.trainingPeaksId)
    }

    @Test
    fun `should not parse data`() {
        // given
        val string = "//////////\nmyFavVar=111"
        val string1 = "//////\nmyFavVar=111"

        // when
        var data = ExternalData(null, null, null)
        data = data.fromSimpleString(string)
        var data1 = ExternalData(null, null, null)
        data1 = data1.fromSimpleString(string1)

        // then
        Assertions.assertNull(data.trainingPeaksId)
        Assertions.assertNull(data.intervalsId)
        Assertions.assertNull(data.trainerRoadId)
        Assertions.assertNull(data1.trainingPeaksId)
        Assertions.assertNull(data1.intervalsId)
        Assertions.assertNull(data1.trainerRoadId)
    }
}
