package org.freekode.tp2intervals.app.workout.schedule

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.freekode.tp2intervals.app.workout.CopyFromCalendarToCalendarRequest
import org.freekode.tp2intervals.app.workout.TrainerRoadSyncMode
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import java.time.LocalDate

data class C2CTodayScheduledRequest(
    val types: List<TrainingType>,
    val skipSynced: Boolean,
    val sourcePlatform: Platform,
    val targetPlatform: Platform,
    val defaultStartTime: String? = null,
    val refreshSynced: Boolean = false,
    val removeStaleTrainerRoad: Boolean = false,
    val trainerRoadSyncMode: TrainerRoadSyncMode? = null,
    val allowStaleRemoval: Boolean = false,
    val mirrorByTrainerRoadId: Boolean = false,
    val allowUnidentifiedSourceRemoval: Boolean = false,
    @param:JsonDeserialize(using = IntervalMinutesDeserializer::class)
    val intervalMinutes: Int? = null,
    val copyOncePreviewToken: String? = null,
    val copyOnceSourceAccount: String? = null,
    val copyOnceTargetAccount: String? = null,
    val calendarFeedSourceAccount: String? = null,
    val calendarFeedTargetAccount: String? = null,
) : Schedulable {
    fun forToday(date: LocalDate = LocalDate.now()) =
        CopyFromCalendarToCalendarRequest(
            date,
            date,
            types,
            skipSynced,
            sourcePlatform,
            targetPlatform,
            defaultStartTime,
            refreshSynced,
            removeStaleTrainerRoad,
            trainerRoadSyncMode,
            allowStaleRemoval,
        )
}

class IntervalMinutesDeserializer : JsonDeserializer<Int>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): Int {
        if (parser.currentToken != JsonToken.VALUE_NUMBER_INT) {
            return context.reportInputMismatch(Int::class.java, "Sync interval must be a whole number of minutes")
        }
        return parser.intValue
    }
}
