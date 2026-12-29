package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class TrainerRoadCalendarFeedParserTest {
    private val parser = TrainerRoadCalendarFeedParser()
    private val today = LocalDate.of(2026, 12, 26)

    @Test
    fun `maps all-day workout and scopes its stable identity to the feed`() {
        val feed = calendar(event("uid-1", "DTSTART;VALUE=DATE:20261226", "1:15 Example", "TSS 65, IF 0.72"))
        val result = parse(feed)
        val workout = result.workouts.single()
        assertEquals("Example (from calendar)", workout.details.name)
        assertEquals(Duration.ofMinutes(75), workout.details.duration)
        assertEquals(65, workout.details.load)
        assertNull(workout.startTime)
        assertEquals(today, workout.date)
        val identity = workout.details.externalData.idFor(Platform.TRAINER_ROAD_CALENDAR)
        assertEquals(
            identity,
            parse(feed)
                .workouts
                .single()
                .details.externalData
                .idFor(Platform.TRAINER_ROAD_CALENDAR),
        )
        assertNotEquals(
            identity,
            parse(feed, "another-code")
                .workouts
                .single()
                .details.externalData
                .idFor(Platform.TRAINER_ROAD_CALENDAR),
        )
    }

    @Test
    fun `converts explicit UTC time and flags unrecognized events for review`() {
        val feed =
            calendar(
                event("uid-1", "DTSTART:20261226T180000Z", "0:30 Ride", "TSS 20"),
                event("uid-2", "DTSTART;VALUE=DATE:20261226", "Rest day", ""),
            )
        val result = parse(feed)
        assertEquals(LocalTime.of(19, 0), result.workouts.single().startTime)
        assertEquals(listOf(today), result.unidentifiedActivityDates)
    }

    @Test
    fun `extracts planned metrics and strips only the title separator`() {
        val workout =
            parse(
                calendar(
                    event(
                        "uid-1",
                        "DTSTART;VALUE=DATE:20261226",
                        "1:00 - Steamboat -2",
                        "TSS 52.75, IF 0.72, kJ(Cal) 531.25.  Description: IF 3",
                    ),
                ),
            ).workouts.single()
        assertEquals("Steamboat -2 (from calendar)", workout.details.name)
        assertEquals(53, workout.details.load)
        assertEquals(52.75, workout.details.calendarMetrics?.tss)
        assertEquals(0.72, workout.details.calendarMetrics?.intensityFactor)
        assertEquals(531.25, workout.details.calendarMetrics?.energyKj)
    }

    @Test
    fun `rejects invalid or conflicting metrics and a blank title`() {
        listOf("TSS -1", "IF 99", "kJ(Cal) NaN", "TSS 50..", "TSS 50, TSS 51").forEach { description ->
            assertThrows(PlatformException::class.java) {
                parse(calendar(event("uid-1", "DTSTART;VALUE=DATE:20261226", "1:00 Ride", description)))
            }
        }
        assertThrows(PlatformException::class.java) {
            parse(calendar(event("uid-1", "DTSTART;VALUE=DATE:20261226", "1:00 -", "")))
        }
    }

    @Test
    fun `refuses recurring and duplicate identities rather than making an unsafe plan`() {
        val recurring =
            event("uid-1", "DTSTART;VALUE=DATE:20261226", "1:00 Ride", "TSS 40")
                .replace("END:VEVENT", "RRULE:FREQ=DAILY\r\nEND:VEVENT")
        val duplicate = event("uid-1", "DTSTART;VALUE=DATE:20261226", "1:00 Ride", "TSS 40")
        assertThrows(PlatformException::class.java) { parse(calendar(recurring)) }
        assertThrows(PlatformException::class.java) { parse(calendar(duplicate, duplicate)) }
    }

    @Test
    fun `records an explicit cancellation using the same stable identity`() {
        val original = event("uid-1", "DTSTART;VALUE=DATE:20261226", "1:00 Ride", "TSS 40")
        val id =
            parse(calendar(original))
                .workouts
                .single()
                .details.externalData.trainerRoadCalendarId
        val cancellation = original.replace("END:VEVENT", "STATUS:CANCELLED\r\nEND:VEVENT")
        val result = parse(calendar(cancellation))
        assertEquals(emptyList<Any>(), result.workouts)
        assertEquals(setOf(id), result.cancelledEventIds)
    }

    private fun parse(
        feed: String,
        code: String = "calendar-code",
    ) = parser.parse(feed, code, today, today, ZoneId.of("Europe/Zurich"))

    private fun event(
        uid: String,
        start: String,
        summary: String,
        description: String,
    ) = "BEGIN:VEVENT\r\nUID:$uid\r\n$start\r\nSUMMARY:$summary\r\nDESCRIPTION:$description\r\nEND:VEVENT"

    private fun calendar(vararg events: String) =
        "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//test//EN\r\n${events.joinToString("\r\n")}\r\nEND:VCALENDAR\r\n"
}
