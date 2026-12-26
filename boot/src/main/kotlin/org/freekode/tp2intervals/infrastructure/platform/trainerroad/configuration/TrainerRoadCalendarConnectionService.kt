package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.infrastructure.PlatformException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

class TrainerRoadCalendarConnectionService(
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    fun test(input: String) {
        read(input)
    }

    fun read(input: String): String {
        val code = calendarCode(input)
        val url = URI("https", null, "api.trainerroad.com", -1, "/v1/calendar/ics/$code", null, null).toURL()
        var connection: HttpURLConnection? = null
        try {
            connection = openConnection(url)
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "text/calendar")
            val status = connection.responseCode
            if (status !in 200..299) {
                throw PlatformException(Platform.TRAINER_ROAD, "Calendar connection failed with HTTP $status.")
            }
            val body = connection.inputStream.use { it.readNBytes(MAX_CALENDAR_BYTES + 1) }
            if (body.size > MAX_CALENDAR_BYTES) {
                throw PlatformException(Platform.TRAINER_ROAD, "Calendar feed is too large to test.")
            }
            val text =
                try {
                    Charsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(body))
                        .toString()
                } catch (e: CharacterCodingException) {
                    throw PlatformException(Platform.TRAINER_ROAD, "The calendar feed is not valid UTF-8.")
                }
            val lines =
                text
                    .removePrefix("\uFEFF")
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            if (lines.firstOrNull() != "BEGIN:VCALENDAR" || lines.lastOrNull() != "END:VCALENDAR") {
                throw PlatformException(Platform.TRAINER_ROAD, "The response is not a complete calendar feed.")
            }
            return text
        } catch (e: IOException) {
            throw PlatformException(
                Platform.TRAINER_ROAD,
                "Could not reach the TrainerRoad calendar. Check your network connection and try again.",
            )
        } finally {
            connection?.disconnect()
        }
    }

    fun calendarCode(input: String): String {
        val value = input.trim()
        if (CODE.matches(value)) return value
        if (value.length > 2_048) invalidCalendarInput()
        val uri =
            try {
                URI(value)
            } catch (e: URISyntaxException) {
                invalidCalendarInput()
            }
        if (
            uri.scheme?.lowercase() !in setOf("https", "webcal") ||
            !uri.host.equals("api.trainerroad.com", ignoreCase = true) ||
            uri.port != -1 ||
            uri.userInfo != null ||
            uri.rawQuery != null ||
            uri.rawFragment != null
        ) {
            invalidCalendarInput()
        }
        val path = uri.rawPath.orEmpty()
        val prefix = "/v1/calendar/ics/"
        if (!path.startsWith(prefix)) invalidCalendarInput()
        return path.removePrefix(prefix).takeIf { CODE.matches(it) } ?: invalidCalendarInput()
    }

    private fun invalidCalendarInput(): Nothing =
        throw PlatformException(Platform.TRAINER_ROAD, "Enter a TrainerRoad calendar URL or calendar code.")

    companion object {
        private val CODE = Regex("[A-Za-z0-9_-]{1,128}")
        private const val MAX_CALENDAR_BYTES = 5_000_000
    }
}
