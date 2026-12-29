package org.freekode.tp2intervals.infrastructure

import org.freekode.tp2intervals.domain.Platform


open class PlatformException(
    val platform: Platform,
    message: String
) : RuntimeException(message)

class TrainerRoadOccurrenceConflictException(val targetActivityId: String) :
    PlatformException(Platform.TRAINING_PEAKS, "Conflicting TrainerRoad occurrence IDs; review the workout before syncing")
