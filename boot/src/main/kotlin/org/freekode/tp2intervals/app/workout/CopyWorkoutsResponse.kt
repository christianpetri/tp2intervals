package org.freekode.tp2intervals.app.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import java.time.LocalDate

enum class SkippedSyncReason {
    DUPLICATE_TRAINERROAD_ID,
    DUPLICATE_SOURCE_ID,
    DUPLICATE_INTERVALS_ID,
    CONFLICTING_TRAINERROAD_ID,
    CONFLICTING_TRAINERROAD_OCCURRENCE_ID,
    PROTECTED_EVENT,
    REFERENCED_TRAININGPEAKS_WORKOUT,
    UNVERIFIED_TRAININGPEAKS_EXTERNAL_ID,
    UNIDENTIFIED_ACTIVITY,
    UNVERIFIED_SOURCE_DELETION,
    COPY_ONCE_UNCERTAIN,
    COPY_ONCE_MISSING,
    COPY_ONCE_TARGET_OUTSIDE_WINDOW,
    COPY_ONCE_SOURCE_OUTSIDE_WINDOW,
    COPY_ONCE_NOTE_UNCERTAIN,
    COPY_ONCE_NOTE_OUTSIDE_WINDOW,
    COPY_ONCE_SOURCE_DATE_CHANGED,
    COPY_ONCE_DATES_DIFFER,
    COPY_ONCE_INVALID_SOURCE_ID,
}

enum class CopyOnceDestinationCheck {
    NOT_FOUND_OR_INACCESSIBLE,
    LOOKUP_FAILED,
    MULTIPLE_MATCHES,
}

data class CopyOncePossibleDestination(
    val id: String,
    val date: LocalDate,
)

data class SkippedSyncWorkout(
    val date: LocalDate,
    val name: String,
    val trainerRoadId: String?,
    val intervalsIds: List<String>,
    val reason: SkippedSyncReason,
    val trainingPeaksIds: List<String> = emptyList(),
    val sourcePlatform: Platform? = null,
    val sourceId: String? = null,
    val sourceEventId: String? = null,
    val targetEventIds: List<String> = emptyList(),
    val outsideDate: LocalDate? = null,
    val relatedDate: LocalDate? = null,
    val destinationCheck: CopyOnceDestinationCheck? = null,
    val possibleDestinations: List<CopyOncePossibleDestination> = emptyList(),
)

data class MatchedSyncWorkout(
    val date: LocalDate,
    val name: String,
    val trainerRoadId: String?,
    val sourcePlatform: Platform? = null,
    val sourceId: String? = null,
    val intervalsId: String? = null,
    val targetDate: LocalDate? = null,
)

data class CopyWorkoutsResponse(
    val copied: Int,
    val filteredOut: Int,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val externalData: ExternalData,
    val alreadySynced: Int = 0,
    val removed: Int = 0,
    val skipped: Int = 0,
    val updated: Int = 0,
    val previewActions: List<SyncPlanAction> = emptyList(),
    val unidentifiedActivityDates: List<LocalDate> = emptyList(),
    val skippedWorkouts: List<SkippedSyncWorkout> = emptyList(),
    val matchedWorkouts: List<MatchedSyncWorkout> = emptyList(),
    val adopted: Int = 0,
    val trackedDates: Int = 0,
    val moveNotes: Int = 0,
)
