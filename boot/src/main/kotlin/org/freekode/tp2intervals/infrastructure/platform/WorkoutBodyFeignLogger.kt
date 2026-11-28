package org.freekode.tp2intervals.infrastructure.platform

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import feign.Logger
import feign.Request
import feign.Response
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.SequenceInputStream
import java.nio.charset.StandardCharsets

class WorkoutBodyFeignLogger : Logger() {
    private val log = LoggerFactory.getLogger(javaClass)
    private val mapper = ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

    override fun log(configKey: String, format: String, vararg args: Any?) = Unit

    override fun logRequest(configKey: String, logLevel: Level, request: Request) {
        logRequestBody(configKey, request)
    }

    internal fun logRequestBody(configKey: String, request: Request) {
        if (!log.isDebugEnabled || !isWorkoutCall(configKey)) return
        val bytes = request.body()
        val body = when {
            bytes == null || bytes.isEmpty() -> "<empty>"
            bytes.size > MAX_BODY_BYTES -> "<omitted: body exceeds 1 MiB>"
            else -> sanitizedJson(String(bytes, request.charset() ?: StandardCharsets.UTF_8))
        }
        log.debug("Feign {} request {} body: {}", configKey, request.httpMethod(), body)
    }

    override fun logAndRebufferResponse(
        configKey: String,
        logLevel: Level,
        response: Response,
        elapsedTime: Long,
    ): Response = logResponseBody(configKey, response)

    internal fun logResponseBody(configKey: String, response: Response): Response {
        if (!log.isDebugEnabled || !isWorkoutCall(configKey)) return response
        val responseBody = response.body()
        if (responseBody == null) {
            log.debug("Feign {} response status={} body: <empty>", configKey, response.status())
            return response
        }
        val stream = responseBody.asInputStream()
        val bytes = stream.readNBytes(MAX_BODY_BYTES + 1)
        if (bytes.size > MAX_BODY_BYTES) {
            log.debug("Feign {} response status={} body: <omitted: body exceeds 1 MiB>", configKey, response.status())
            return response.toBuilder()
                .body(SequenceInputStream(ByteArrayInputStream(bytes), stream), responseBody.length())
                .build()
        }
        stream.close()
        val body = sanitizedJson(String(bytes, StandardCharsets.UTF_8))
        log.debug("Feign {} response status={} body: {}", configKey, response.status(), body)
        return response.toBuilder().body(bytes).build()
    }

    private fun sanitizedJson(body: String): String {
        val tree = try {
            mapper.readTree(body)
        } catch (_: JsonProcessingException) {
            return "<omitted: invalid or non-JSON body>"
        } ?: return "<omitted: invalid or non-JSON body>"
        if (!tree.isObject && !tree.isArray) return "<omitted: non-object JSON body>"
        val sanitized = mapper.writeValueAsString(sanitize(tree, emptyList(), 0))
        return if (sanitized.toByteArray(StandardCharsets.UTF_8).size > MAX_BODY_BYTES) {
            "<omitted: sanitized body exceeds 1 MiB>"
        } else {
            sanitized
        }
    }

    private fun sanitize(node: JsonNode, path: List<String>, depth: Int): JsonNode {
        if (depth > 64) return mapper.nodeFactory.textNode("[depth limit]")
        if (node.isObject) {
            val result: ObjectNode = mapper.createObjectNode()
            node.fields().forEachRemaining { (name, value) ->
                val key = name.lowercase()
                val safeName = if (key in SAFE_FIELD_NAMES || (SAFE_FIELD_NAME.matches(name) && !isSensitiveField(key))) {
                    name
                } else {
                    "_redacted_key_${result.size()}"
                }
                val sanitized = if (isSensitiveField(key)) {
                    mapper.nodeFactory.textNode("[redacted]")
                } else if (key == "structure" && value.isTextual) {
                    val nested = try {
                        mapper.readTree(value.textValue())
                    } catch (_: JsonProcessingException) {
                        null
                    }
                    if (nested != null && (nested.isObject || nested.isArray)) {
                        mapper.nodeFactory.textNode(mapper.writeValueAsString(sanitize(nested, path + key, depth + 1)))
                    } else {
                        mapper.nodeFactory.textNode("[redacted]")
                    }
                } else {
                    sanitize(value, path + key, depth + 1)
                }
                result.set<JsonNode>(safeName, sanitized)
            }
            return result
        }
        if (node.isArray) {
            val result: ArrayNode = mapper.createArrayNode()
            node.forEach { result.add(sanitize(it, path, depth + 1)) }
            return result
        }
        if (node.isNull) return mapper.nodeFactory.nullNode()
        val key = path.lastOrNull().orEmpty()
        if (node.isNumber && key in METRIC_FIELDS && path.any { it in METRIC_CONTEXTS }) return node
        if (node.isBoolean && key in BOOLEAN_FIELDS && path.any { it in METRIC_CONTEXTS }) return node
        if (node.isTextual && key in ENUM_FIELDS && node.textValue() in SAFE_ENUM_VALUES) return node
        return mapper.nodeFactory.textNode("[redacted]")
    }

    private fun isSensitiveField(key: String): Boolean =
        key.endsWith("id") || SENSITIVE_PARTS.any { it in key }

    private fun isWorkoutCall(configKey: String): Boolean {
        val client = configKey.substringBefore('#')
        val method = configKey.substringAfter('#').substringBefore('(')
        return when (client) {
            "IntervalsApiClient" -> method in intervalsWorkoutMethods
            "TrainingPeaksReconciliationApiClient" -> method in trainingPeaksWorkoutMethods
            "TrainerRoadApiClient" -> method in trainerRoadWorkoutMethods
            else -> false
        }
    }

    private companion object {
        const val MAX_BODY_BYTES = 1024 * 1024
        val SAFE_FIELD_NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")
        val SENSITIVE_PARTS = setOf(
            "cookie", "token", "authorization", "password", "secret", "apikey", "api_key",
            "email", "phone", "address", "username", "member", "athlete", "description",
            "name", "note", "comment", "location", "url", "uri",
        )
        val METRIC_CONTEXTS = setOf(
            "workoutdata", "intervaldata", "workout_doc", "structure", "steps", "power",
            "_power", "targets", "length", "starttarget", "intervals", "workout",
        )
        val METRIC_FIELDS = setOf(
            "tick", "ftppercent", "start", "end", "starttarget", "starttargetpowerpercent",
            "endtargetpowerpercent", "duration", "moving_time", "distance", "length",
            "value", "minvalue", "maxvalue", "reps", "repetitions",
        )
        val BOOLEAN_FIELDS = setOf("isfake", "testinterval", "ramp", "warmup", "cooldown")
        val ENUM_FIELDS = setOf("type", "target", "unit", "units", "primaryintensitymetric", "primarylengthmetric")
        val SAFE_ENUM_VALUES = setOf(
            "step", "repetition", "rampUp", "rampDown", "duration", "distance", "second", "meter",
            "POWER", "HR", "PACE", "%ftp", "%lthr", "percentOfFtp", "percentOfThresholdHr",
            "percentOfThresholdPace",
        )
        val SAFE_FIELD_NAMES = METRIC_CONTEXTS + METRIC_FIELDS + BOOLEAN_FIELDS + ENUM_FIELDS + setOf(
            "id", "workoutid", "name", "description", "calendar", "workouts", "events", "workout",
            "intervals", "intervaldata", "workoutdata", "workout_doc", "structure", "steps", "targets",
            "start_date_local", "category", "icu_training_load", "paired_activity_id", "tss",
            "workoutname", "workoutdescription", "isoutside", "goals", "workoutlevel",
            "visualizationdistanceunit", "pace", "hr", "cadence", "intensity", "power",
        )
        val intervalsWorkoutMethods = setOf("getEvents", "getEventsForReconciliation", "createWorkouts", "createEvent", "updateEvent")
        val trainingPeaksWorkoutMethods = setOf("getWorkouts", "getWorkout", "createWorkout", "updateWorkout")
        val trainerRoadWorkoutMethods = setOf("getCalendarTimeline", "findWorkouts", "getWorkout")
    }
}
