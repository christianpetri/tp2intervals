package org.freekode.tp2intervals.domain.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform

data class SourceEventKey private constructor(
    val platform: Platform,
    val id: String,
) {
    override fun toString(): String =
        "tp2i:v1:${when (platform) {
            Platform.TRAINER_ROAD -> "tr"
            Platform.TRAINER_ROAD_CALENDAR -> "trcal"
            Platform.TRAINING_PEAKS -> "tp"
            else -> error("Invalid source event key")
        }}:$id"

    companion object {
        private val pattern = Regex("""tp2i:v1:(tr|trcal|tp):([A-Za-z0-9-]{1,128})""")

        fun parse(value: String?): SourceEventKey? {
            val match = value?.let { pattern.matchEntire(it) } ?: return null
            return SourceEventKey(
                when (match.groupValues[1]) {
                    "tr" -> Platform.TRAINER_ROAD
                    "trcal" -> Platform.TRAINER_ROAD_CALENDAR
                    else -> Platform.TRAINING_PEAKS
                },
                match.groupValues[2],
            )
        }

        fun parseTrainingPeaksExternalId(value: String?): SourceEventKey? {
            val prefixed = parse(value)
            if (prefixed != null) return prefixed.takeIf { it.platform == Platform.TRAINING_PEAKS }
            if (value == null || !value.all { it in '0'..'9' } || (value.toLongOrNull() ?: 0) <= 0) return null
            return from(Platform.TRAINING_PEAKS, ExternalData.empty().withTrainingPeaks(value))
        }

        fun from(
            platform: Platform,
            data: ExternalData,
        ): SourceEventKey? {
            val id =
                when (platform) {
                    Platform.TRAINER_ROAD -> data.trainerRoadActivityId
                    Platform.TRAINER_ROAD_CALENDAR -> data.trainerRoadCalendarId
                    Platform.TRAINING_PEAKS -> data.trainingPeaksId
                    else -> null
                } ?: return null
            val key = SourceEventKey(platform, id)
            return key.takeIf { parse(it.toString()) == it }
        }
    }
}
