package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import org.freekode.tp2intervals.app.confguration.ConfigurationService
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.rest.configuration.ConfigurationController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class TrainerRoadCalendarConnectionServiceTest {
    @Test
    fun `tests a code and supported calendar links against the fixed TrainerRoad host`() {
        val connection = mock(HttpURLConnection::class.java)
        `when`(connection.responseCode).thenReturn(200)
        `when`(connection.inputStream).thenAnswer {
            ByteArrayInputStream("BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n".toByteArray())
        }
        val urls = mutableListOf<URL>()
        val service =
            TrainerRoadCalendarConnectionService {
                urls.add(it)
                connection
            }

        service.test("test-code")
        service.test("https://api.trainerroad.com/v1/calendar/ics/test-code")
        service.test("webcal://api.trainerroad.com/v1/calendar/ics/test-code")

        assertEquals(3, urls.size)
        assertEquals(setOf("https://api.trainerroad.com/v1/calendar/ics/test-code"), urls.map(URL::toString).toSet())
        verify(connection, org.mockito.Mockito.times(3)).instanceFollowRedirects = false
    }

    @Test
    fun `rejects invalid URLs without opening a connection or exposing their contents`() {
        var attempted = false
        val service =
            TrainerRoadCalendarConnectionService {
                attempted = true
                throw AssertionError("Unexpected network request")
            }
        val invalidInputs =
            listOf(
                "",
                "https://example.test/v1/calendar/ics/private-code",
                "https://api.trainerroad.com.evil.test/v1/calendar/ics/private-code",
                "https://user@api.trainerroad.com/v1/calendar/ics/private-code",
                "https://api.trainerroad.com:443/v1/calendar/ics/private-code",
                "https://api.trainerroad.com/v1/calendar/ics/private-code?secret=value",
                "https://api.trainerroad.com/v1/calendar/ics/private-code/extra",
            )
        for (input in invalidInputs) {
            val error = assertThrows(PlatformException::class.java) { service.test(input) }
            assertFalse(error.message.orEmpty().contains("private-code"))
        }
        assertFalse(attempted)
    }

    @Test
    fun `reports HTTP failures incomplete feeds and network errors without revealing the code`() {
        val connection = mock(HttpURLConnection::class.java)
        val service = TrainerRoadCalendarConnectionService { connection }
        `when`(connection.responseCode).thenReturn(302, 200, 200)
        `when`(connection.inputStream).thenReturn(
            ByteArrayInputStream("not a calendar".toByteArray()),
            ByteArrayInputStream(ByteArray(5_000_001)),
        )
        assertEquals(
            "Calendar connection failed with HTTP 302.",
            assertThrows(PlatformException::class.java) { service.test("private-code") }.message,
        )
        assertEquals(
            "The response is not a complete calendar feed.",
            assertThrows(PlatformException::class.java) { service.test("private-code") }.message,
        )
        assertEquals(
            "Calendar feed is too large to test.",
            assertThrows(PlatformException::class.java) { service.test("private-code") }.message,
        )
        val offline = TrainerRoadCalendarConnectionService { throw IOException("private-code") }
        val error = assertThrows(PlatformException::class.java) { offline.test("private-code") }
        assertFalse(error.message.orEmpty().contains("private-code"))
        assertEquals(null, error.cause)
    }

    @Test
    fun `calendar test endpoint uses the supplied value without saving`() {
        val configuration = mock(ConfigurationService::class.java)
        val mvc = MockMvcBuilders.standaloneSetup(ConfigurationController(configuration)).build()

        mvc
            .perform(
                post("/api/configuration/trainer-road/calendar/test")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"calendarFeed":"test-code"}"""),
            ).andExpect(status().isOk)

        verify(configuration).testTrainerRoadCalendarConnection("test-code")
        org.mockito.Mockito.verifyNoMoreInteractions(configuration)
    }
}
