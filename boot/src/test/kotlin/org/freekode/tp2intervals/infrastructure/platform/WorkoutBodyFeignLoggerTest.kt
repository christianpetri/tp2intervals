package org.freekode.tp2intervals.infrastructure.platform

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger as LogbackLogger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import feign.Request
import feign.Response
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory

class WorkoutBodyFeignLoggerTest {
    private val configKey = "TrainingPeaksReconciliationApiClient#createWorkout(String,CreateTPWorkoutRequestDTO)"
    private val bodyLogger = WorkoutBodyFeignLogger()

    @Test
    fun `redacts sensitive values and dynamic keys while preserving structure metrics and response`() = capture { events ->
        val json = """{"name":"Private name","workoutId":"id-123","authorization":"Bearer secret","alice@example.com":"personal","newSecret":"personal","NewWorkoutField":"private value","structure":"{\"steps\":[{\"type\":\"step\",\"length\":{\"value\":300},\"targets\":[{\"minValue\":75,\"maxValue\":80}],\"name\":\"private step\"}]}"}"""
        val request = request(json)
        val response = response(request, json.toByteArray())
        bodyLogger.logRequestBody(configKey, request)
        val replay = bodyLogger.logResponseBody(configKey, response)
        val text = events.list.joinToString("\n") { it.formattedMessage }
        for (secret in listOf("Private name", "id-123", "Bearer secret", "alice@example.com", "newSecret", "private value", "personal", "private step", "example.test")) {
            assertFalse(text.contains(secret), secret)
        }
        assertTrue(text.contains("[redacted]"))
        assertTrue(text.contains("NewWorkoutField"))
        assertTrue(text.contains("300"))
        assertTrue(text.contains("minValue"))
        assertArrayEquals(json.toByteArray(), replay.body().asInputStream().use { it.readAllBytes() })
    }

    @Test
    fun `omits oversized sanitized output while preserving the original response`() = capture { events ->
        val json = """{"workoutdata":[${List(100_000) { "0" }.joinToString(",")}]}"""
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        assertTrue(bytes.size < 1024 * 1024)
        bodyLogger.logRequestBody(configKey, request(json))
        val replay = bodyLogger.logResponseBody(configKey, response(request(""), bytes))
        assertEquals(2, events.list.size)
        assertTrue(events.list.all { it.formattedMessage.contains("sanitized body exceeds 1 MiB") })
        assertArrayEquals(bytes, replay.body().asInputStream().use { it.readAllBytes() })
    }

    @Test
    fun `omits malformed, scalar, oversized and unrelated bodies`() = capture { events ->
        bodyLogger.logRequestBody(configKey, request("not json secret"))
        bodyLogger.logRequestBody(configKey, request("""{"structure":{}} trailing-secret"""))
        bodyLogger.logRequestBody(configKey, request("\"scalar secret\""))
        bodyLogger.logRequestBody(configKey, request("x".repeat(1024 * 1024 + 1)))
        bodyLogger.logRequestBody("TrainerRoadApiClient#getActivities()", request("""{"name":"secret"}"""))
        val text = events.list.joinToString("\n") { it.formattedMessage }
        assertTrue(text.contains("invalid or non-JSON"))
        assertTrue(text.contains("non-object JSON"))
        assertTrue(text.contains("body exceeds 1 MiB"))
        assertFalse(text.contains("secret"))
        assertFalse(text.contains("getActivities"))
    }

    @Test
    fun `preserves TrainerRoad and Intervals power samples without logging workout text`() = capture { events ->
        val tr = """{"Workout":{"WorkoutData":[{"Tick":10,"FtpPercent":75}],"IntervalData":[{"Start":10,"End":30,"StartTarget":[75,80],"Name":"private"}]}}"""
        val icu = """{"workout_doc":{"steps":[{"duration":20,"power":{"units":"%ftp","start":75,"end":80},"text":"private"}]}}"""
        bodyLogger.logRequestBody("TrainerRoadApiClient#getWorkout(String)", request(tr))
        bodyLogger.logRequestBody("IntervalsApiClient#createEvent(String,Event)", request(icu))
        val text = events.list.joinToString("\n") { it.formattedMessage }
        assertTrue(text.contains(""""Tick":10"""))
        assertTrue(text.contains(""""FtpPercent":75"""))
        assertTrue(text.contains(""""StartTarget":[75,80]"""))
        assertTrue(text.contains(""""duration":20"""))
        assertTrue(text.contains(""""units":"%ftp""""))
        assertFalse(text.contains("private"))
    }

    @Test
    fun `replays oversized known and unknown length streams`() = capture { events ->
        val bytes = ByteArray(1024 * 1024 + 37) { (it % 251).toByte() }
        for (length in listOf(bytes.size, null)) {
            val response = Response.builder().status(200).reason("OK").request(request(""))
                .headers(emptyMap()).body(ByteArrayInputStream(bytes), length).build()
            val replay = bodyLogger.logResponseBody(configKey, response)
            assertArrayEquals(bytes, replay.body().asInputStream().use { it.readAllBytes() })
        }
        assertEquals(2, events.list.size)
        assertTrue(events.list.all { it.formattedMessage.contains("body exceeds 1 MiB") })
    }

    @Test
    fun `does not read or log bodies when developer logger is off`() = capture(Level.OFF) { events ->
        val bytes = """{"WorkoutData":[{"Tick":10,"FtpPercent":75}]}""".toByteArray()
        val response = response(request(""), bytes)
        bodyLogger.logRequestBody(configKey, request("private"))
        val replay = bodyLogger.logResponseBody(configKey, response)
        assertTrue(events.list.isEmpty())
        assertTrue(replay === response)
    }

    private fun request(body: String): Request = Request.create(
        Request.HttpMethod.POST, "https://example.test/workouts?token=secret",
        mapOf("Authorization" to listOf("Bearer secret")), body.toByteArray(StandardCharsets.UTF_8), StandardCharsets.UTF_8, null,
    )

    private fun response(request: Request, bytes: ByteArray): Response = Response.builder()
        .status(200).reason("OK").request(request).headers(emptyMap()).body(bytes).build()

    private fun capture(level: Level = Level.DEBUG, block: (ListAppender<ILoggingEvent>) -> Unit) {
        val logger = LoggerFactory.getLogger(WorkoutBodyFeignLogger::class.java) as LogbackLogger
        val previous = logger.level
        val appender = ListAppender<ILoggingEvent>().apply { context = logger.loggerContext; start() }
        logger.level = level
        logger.addAppender(appender)
        try {
            block(appender)
        } finally {
            logger.detachAppender(appender)
            logger.level = previous
            appender.stop()
        }
    }

    @Test
    fun `handles null numeric and object structure values safely`() =
        capture { events ->
            bodyLogger.logRequestBody(configKey, request("""{"structure":null}"""))
            bodyLogger.logRequestBody(configKey, request("""{"structure":123}"""))
            bodyLogger.logRequestBody(configKey, request("""{"structure":{"steps":[{"length":{"value":300}}]}}"""))
            assertTrue(events.list[0].formattedMessage.contains(""""structure":null"""))
            assertTrue(events.list[1].formattedMessage.contains(""""structure":"[redacted]""""))
            assertTrue(events.list[2].formattedMessage.contains(""""value":300"""))
        }
}
