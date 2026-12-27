package org.freekode.tp2intervals.app.workout

import io.swagger.v3.oas.annotations.media.Schema
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import java.time.LocalDate

data class CopyFromCalendarToCalendarRequest(
    @field:Schema(description = "First day in the inclusive date range.", example = "2026-01-01")
    val startDate: LocalDate,
    @field:Schema(description = "Last day in the inclusive date range.", example = "2026-01-01")
    val endDate: LocalDate,
    val types: List<TrainingType>,
    val skipSynced: Boolean,
    val sourcePlatform: Platform,
    val targetPlatform: Platform,
    val defaultStartTime: String? = null,
    val refreshSynced: Boolean = false,
    val removeStaleTrainerRoad: Boolean = false,
    @field:Schema(
        description = "Required for preview. COPY_ONCE is supported only between TrainingPeaks and Intervals. MIRROR may delete workouts.",
    )
    val trainerRoadSyncMode: TrainerRoadSyncMode? = null,
    @field:Schema(description = "Explicitly permit stale removal; required for MIRROR.")
    val allowStaleRemoval: Boolean = false,
    @field:Schema(description = "The complete previewActions from the approved preview, used to detect a changed plan.")
    val expectedActions: List<SyncPlanAction>? = null,
    @field:Schema(description = "For TrainerRoad MIRROR, the unidentifiedActivityDates from the approved preview.")
    val expectedUnidentifiedActivityDates: List<LocalDate>? = null,
    val copyOnceMoveNotes: Boolean = false,
    val allowCopyOnceSourceWrite: Boolean = false,
    @field:Schema(description = "Optional approved subset of ADD actions, for ADD_MISSING with expectedActions.")
    val selectedAddActions: List<SyncPlanAction>? = null,
)

enum class TrainerRoadSyncMode {
    MIRROR,
    ADD_MISSING,
    COPY_ONCE,
}

data class SyncPlanAction(
    val action: SyncAction,
    val date: LocalDate,
    val name: String,
    val trainerRoadId: String?,
    val intervalsId: String?,
    val trainingPeaksId: String? = null,
    val sourcePlatform: Platform? = null,
    val sourceId: String? = null,
    val previousDate: LocalDate? = null,
    val sourceEventId: String? = null,
    val noteId: String? = null,
    val targetDate: LocalDate? = null,
    val previousNoteDate: LocalDate? = null,
    val sourceAccount: String? = null,
    val targetAccount: String? = null,
    @field:Schema(description = "Whether this action records a verified existing copy as a new local link.")
    val recordsCopyOnceLink: Boolean = false,
)

enum class SyncAction {
    ADD,
    UPDATE,
    REMOVE,
    ADOPT,
    TRACK_COPY_ONCE_DATE,
    CREATE_MOVE_NOTE,
    UPDATE_MOVE_NOTE,
}
