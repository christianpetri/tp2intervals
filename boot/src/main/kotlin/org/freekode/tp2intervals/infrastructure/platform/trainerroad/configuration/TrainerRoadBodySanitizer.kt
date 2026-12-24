package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets

object TrainerRoadBodySanitizer {
    private val log = LoggerFactory.getLogger(TrainerRoadBodySanitizer::class.java)
    private val safeKey = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
    private val sensitiveKey = Regex("pass|secret|token|cookie|auth|session|key|credential|csrf|jwt|bearer", RegexOption.IGNORE_CASE)

    fun logResponse(
        headers: Map<String, Collection<String>>,
        bytes: ByteArray,
        mapper: ObjectMapper,
    ) {
        val type =
            headers.entries
                .firstOrNull { it.key.equals("content-type", ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase()
        when (type) {
            "application/json" -> logJson(bytes, mapper)
            "text/html" -> logHtml(bytes)
            else -> logOmitted("unsupported content type")
        }
    }

    fun logOmitted(reason: String) {
        log.info("TrainerRoad connection test sanitized body: <{}>", reason)
    }

    private fun logJson(
        bytes: ByteArray,
        mapper: ObjectMapper,
    ) {
        val parsed =
            try {
                mapper.readTree(bytes)
            } catch (e: JsonProcessingException) {
                logOmitted("invalid JSON")
                return
            }
        if (parsed == null || !parsed.isObject) {
            logOmitted("non-object JSON")
            return
        }
        val result = sanitizeJson(parsed, mapper, 0)
        log.info("TrainerRoad connection test sanitized JSON: {}", mapper.writeValueAsString(result))
    }

    private fun sanitizeJson(
        node: JsonNode,
        mapper: ObjectMapper,
        depth: Int,
    ): JsonNode {
        if (depth >= 4) return mapper.nodeFactory.textNode("<redacted>")
        if (node.isObject) {
            val result = mapper.createObjectNode()
            val fields = node.fields()
            var count = 0
            while (fields.hasNext() && count++ < 40) {
                val (name, value) = fields.next()
                if (!safeKey.matches(name) || sensitiveKey.containsMatchIn(name)) continue
                when {
                    depth == 0 && name == "MemberId" && value.isIntegralNumber && value.canConvertToLong() ->
                        result.put(name, value.longValue())
                    depth == 0 &&
                        name == "Username" &&
                        value.isTextual &&
                        value.textValue().matches(Regex("[A-Za-z0-9._-]{1,128}")) ->
                        result.put(name, value.textValue())
                    else -> result.set<JsonNode>(name, sanitizeJson(value, mapper, depth + 1))
                }
            }
            return result
        }
        if (node.isArray) {
            val result = mapper.createArrayNode()
            node.take(5).forEach { result.add(sanitizeJson(it, mapper, depth + 1)) }
            return result
        }
        return mapper.nodeFactory.textNode("<redacted>")
    }

    private fun logHtml(bytes: ByteArray) {
        val body = bytes.toString(StandardCharsets.UTF_8)
        val title = if (body.contains("Just a moment...", ignoreCase = true)) "Just a moment..." else "<redacted>"
        val message =
            if (body.contains("Enable JavaScript and cookies to continue", ignoreCase = true)) {
                "Enable JavaScript and cookies to continue"
            } else {
                "<redacted>"
            }
        log.info(
            "TrainerRoad connection test sanitized HTML: <title>{}</title><noscript>{}</noscript> remaining-content=<redacted>",
            title,
            message,
        )
    }
}
