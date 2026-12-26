package org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.workout.SourceEventKey

internal fun intervalsExternalIdentity(
    id: Long,
    description: String?,
    externalId: String?,
): Pair<ExternalData, Boolean> {
    val text = description.orEmpty()
    var data = ExternalData.empty().withIntervals(id.toString()).fromSimpleString(text)
    val key = SourceEventKey.parse(externalId)
    var conflict =
        ExternalData.hasAmbiguousMetadata(text) ||
            (externalId?.startsWith("tp2i:") == true && key == null)
    if (key != null) {
        when (key.platform) {
            Platform.TRAINING_PEAKS -> {
                val ids = ExternalData.idsInDescription(Platform.TRAINING_PEAKS, text)
                conflict = conflict || ids.any { it != key.id }
                data = data.withTrainingPeaks(key.id)
            }
            Platform.TRAINER_ROAD -> {
                val ids = ExternalData.trainerRoadActivityIdsInDescription(text)
                conflict = conflict || ids.any { it != key.id }
                data = data.withTrainerRoadActivity(key.id)
            }
            Platform.TRAINER_ROAD_CALENDAR -> {
                val ids = ExternalData.idsInDescription(Platform.TRAINER_ROAD_CALENDAR, text)
                conflict = conflict || ids.any { it != key.id }
                data = data.withTrainerRoadCalendar(key.id)
            }
            else -> error("Invalid source event key")
        }
    }
    return data to conflict
}
