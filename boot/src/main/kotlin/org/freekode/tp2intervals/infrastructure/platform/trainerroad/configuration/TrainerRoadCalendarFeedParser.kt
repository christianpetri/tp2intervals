package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import net.fortuna.ical4j.data.CalendarBuilder
import net.fortuna.ical4j.data.ParserException
import net.fortuna.ical4j.model.Component
import net.fortuna.ical4j.model.Property
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutDetails.CalendarMetrics
import org.freekode.tp2intervals.infrastructure.PlatformException
import java.io.IOException
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.math.roundToInt

class TrainerRoadCalendarFeedParser {
    fun parse(
        feed: String,
        calendarCode: String,
        startDate: LocalDate,
        endDate: LocalDate,
        zone: ZoneId,
    ): TrainerRoadReconciliationSource {
        val calendar =
            try {
                CalendarBuilder().build(StringReader(feed))
            } catch (e: ParserException) {
                invalidFeed()
            } catch (e: IOException) {
                invalidFeed()
            }
        val workouts = mutableListOf<Workout>()
        val unidentifiedDates = mutableListOf<LocalDate>()
        val cancelled = mutableSetOf<String>()
        val ids = mutableSetOf<String>()
        for (event in calendar.components.filter { it.name == Component.VEVENT }) {
            val properties = event.properties

            fun value(name: String): String? {
                val found = properties.filter { it.name == name }
                if (found.size > 1) invalidFeed()
                return found.singleOrNull()?.value
            }
            if (properties.any { it.name in setOf(Property.RRULE, Property.RDATE, Property.RECURRENCE_ID) }) {
                invalidFeed()
            }
            val uid = value(Property.UID)?.takeIf { it.isNotBlank() } ?: invalidFeed()
            if (!ids.add(uid)) invalidFeed()
            val start = properties.filter { it.name == Property.DTSTART }.singleOrNull() ?: invalidFeed()
            val dateTime = parseStart(start, zone)
            if (dateTime.first !in startDate..endDate) continue
            val status = value(Property.STATUS)
            if (status == "CANCELLED") {
                cancelled.add(stableId(calendarCode, uid))
                continue
            }
            if (status != null && status != "CONFIRMED") {
                unidentifiedDates.add(dateTime.first)
                continue
            }
            val summary = value(Property.SUMMARY).orEmpty()
            val match = SUMMARY.matchEntire(summary)
            if (match == null) {
                unidentifiedDates.add(dateTime.first)
                continue
            }
            val hours = match.groupValues[1].toLongOrNull() ?: invalidFeed()
            val minutes = match.groupValues[2].toLongOrNull() ?: invalidFeed()
            if (hours > 24 || minutes > 59 || hours * 60 + minutes == 0L) invalidFeed()
            val description = value(Property.DESCRIPTION).orEmpty()
            val metricText = description.split(Regex("Description:", RegexOption.IGNORE_CASE), limit = 2).first()

            fun metric(
                pattern: Regex,
                max: Double,
            ): Double? {
                val values =
                    pattern
                        .findAll(metricText)
                        .map {
                            val raw = it.groupValues[1].removeSuffix(".")
                            if (!NUMBER.matches(raw)) invalidFeed()
                            raw
                                .toDoubleOrNull()
                                ?.takeIf { value -> value.isFinite() && value >= 0 && value <= max }
                                ?: invalidFeed()
                        }.toList()
                        .distinct()
                if (values.size > 1) invalidFeed()
                return values.singleOrNull()
            }
            val metrics = CalendarMetrics(metric(TSS, 10000.0), metric(IF, 5.0), metric(ENERGY, 1000000.0))
            val name = match.groupValues[3].replace(Regex("""^-\s+"""), "").trim()
            if (name.isEmpty() || name == "-") invalidFeed()
            val id = stableId(calendarCode, uid)
            workouts.add(
                Workout(
                    WorkoutDetails(
                        TrainingType.BIKE,
                        "$name (from calendar)",
                        description,
                        Duration.ofMinutes(hours * 60 + minutes),
                        metrics.tss?.roundToInt(),
                        ExternalData.empty().withTrainerRoadCalendar(id),
                        calendarMetrics = metrics,
                    ),
                    dateTime.first,
                    null,
                    dateTime.second,
                ),
            )
        }
        return TrainerRoadReconciliationSource(workouts, unidentifiedDates.distinct().sorted(), cancelled)
    }

    private fun parseStart(
        property: Property,
        zone: ZoneId,
    ): Pair<LocalDate, java.time.LocalTime?> {
        val raw = property.value
        try {
            if (raw.matches(Regex("\\d{8}"))) {
                return LocalDate.parse(raw, DateTimeFormatter.BASIC_ISO_DATE) to null
            }
            val utc = raw.endsWith("Z")
            val local = LocalDateTime.parse(raw.removeSuffix("Z"), DATE_TIME)
            val timezone = property.parameters.firstOrNull { it.name == "TZID" }?.value
            val converted =
                when {
                    utc -> local.atZone(ZoneOffset.UTC).withZoneSameInstant(zone).toLocalDateTime()
                    timezone != null -> local.atZone(ZoneId.of(timezone)).withZoneSameInstant(zone).toLocalDateTime()
                    else -> local
                }
            return converted.toLocalDate() to converted.toLocalTime()
        } catch (e: DateTimeParseException) {
            invalidFeed()
        } catch (e: java.time.DateTimeException) {
            invalidFeed()
        }
    }

    fun calendarIdentity(calendarCode: String): String = stableId(calendarCode, "tp2intervals-calendar-account")

    private fun stableId(
        calendarCode: String,
        uid: String,
    ): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest("$calendarCode\u0000$uid".toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun invalidFeed(): Nothing =
        throw PlatformException(Platform.TRAINER_ROAD, "The calendar feed contains unsupported or invalid events; nothing was changed.")

    companion object {
        private val SUMMARY = Regex("""(\d{1,2}):(\d{2})\s+(.+)""")
        private val TSS = Regex("""(?:^|[,;])\s*TSS\s*:?\s*([^,;\s]+)""", RegexOption.IGNORE_CASE)
        private val IF = Regex("""(?:^|[,;])\s*IF\s*:?\s*([^,;\s]+)""", RegexOption.IGNORE_CASE)
        private val ENERGY = Regex("""(?:^|[,;])\s*kJ(?:\(Cal\))?\s*:?\s*([^,;\s]+)""", RegexOption.IGNORE_CASE)
        private val NUMBER = Regex("""(?:\d+(?:\.\d+)?|\.\d+)""")
        private val DATE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    }
}
