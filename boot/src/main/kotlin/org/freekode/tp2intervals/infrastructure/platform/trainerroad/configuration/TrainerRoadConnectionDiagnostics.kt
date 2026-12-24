package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import org.slf4j.LoggerFactory

object TrainerRoadConnectionDiagnostics {
    enum class Outcome {
        RESPONSE,
        HTTP_ERROR,
        TRANSPORT_ERROR,
        DECODE_ERROR,
    }

    private val log = LoggerFactory.getLogger(TrainerRoadConnectionDiagnostics::class.java)
    private val safeValue = Regex("[A-Za-z0-9._-]{1,128}")
    private val mediaType = Regex("[A-Za-z0-9!#\$&^_.+-]{1,64}/[A-Za-z0-9!#\$&^_.+-]{1,64}")
    private val cacheStatuses = setOf("HIT", "MISS", "EXPIRED", "STALE", "BYPASS", "DYNAMIC", "REVALIDATED", "UPDATING", "NONE", "UNKNOWN")
    private val rayId = Regex("[0-9a-fA-F]{16,32}(?:-[A-Za-z0-9]{2,8})?")

    fun isCloudflareChallenge(headers: Map<String, Collection<String>>): Boolean =
        headers.entries.any { (name, values) ->
            name.equals("cf-mitigated", ignoreCase = true) &&
                values.any { it.trim().equals("challenge", ignoreCase = true) }
        }

    fun challengeMessage(headers: Map<String, Collection<String>>): String {
        val ray = firstValue(headers, "cf-ray")?.takeIf { rayId.matches(it) }
        val message = "Cloudflare presented a security challenge that the app cannot complete. Contact TrainerRoad support."
        return if (ray == null) message else "$message Ray ID: $ray."
    }

    fun logResponse(
        status: Int,
        headers: Map<String, Collection<String>>,
        durationMillis: Long,
        outcome: Outcome,
    ) {
        log.info(
            "TrainerRoad connection test response: status={} cf-mitigated={} cf-ray={} server={} content-type={} content-length={} cf-cache-status={} retry-after={} duration-ms={} outcome={} java-major={} os={} arch={} content-encoding={} transfer-encoding={} location={} www-authenticate={} cf-chl-out={} cf-chl-bypass={} server-timing={} alt-svc={}",
            if (status > 0) status.toString() else "<unavailable>",
            headerValue(headers, "cf-mitigated"),
            headerValue(headers, "cf-ray"),
            server(headers),
            contentType(headers),
            contentLength(headers),
            cacheStatus(headers),
            presence(headers, "retry-after"),
            durationMillis,
            outcome.name.lowercase(),
            Runtime.version().feature(),
            osFamily(),
            architecture(),
            allowedHeader(headers, "content-encoding", setOf("gzip", "br", "deflate", "identity", "zstd")),
            allowedHeader(headers, "transfer-encoding", setOf("chunked", "identity")),
            presence(headers, "location"),
            presence(headers, "www-authenticate"),
            presence(headers, "cf-chl-out"),
            presence(headers, "cf-chl-bypass"),
            presence(headers, "server-timing"),
            presence(headers, "alt-svc"),
        )
    }

    private fun osFamily(): String {
        val name = System.getProperty("os.name", "").lowercase()
        return when {
            name.startsWith("windows") -> "windows"
            name.startsWith("linux") -> "linux"
            name.startsWith("mac") -> "macos"
            else -> "<other>"
        }
    }

    private fun architecture(): String =
        when (System.getProperty("os.arch", "").lowercase()) {
            "amd64", "x86_64" -> "x86_64"
            "aarch64", "arm64" -> "arm64"
            "x86", "i386", "i486", "i586", "i686" -> "x86"
            else -> "<other>"
        }

    private fun allowedHeader(
        headers: Map<String, Collection<String>>,
        name: String,
        allowed: Set<String>,
    ): String {
        val value = firstValue(headers, name) ?: return "<missing>"
        val normalized = value.lowercase()
        return if (normalized in allowed) normalized else "<other>"
    }

    private fun firstValue(
        headers: Map<String, Collection<String>>,
        name: String,
    ): String? =
        headers.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.firstOrNull()

    private fun server(headers: Map<String, Collection<String>>): String {
        val value = firstValue(headers, "server") ?: return "<missing>"
        return if (value.equals("cloudflare", ignoreCase = true)) "cloudflare" else "<other>"
    }

    private fun contentType(headers: Map<String, Collection<String>>): String {
        val value = firstValue(headers, "content-type") ?: return "<missing>"
        val type = value.substringBefore(';').trim()
        return if (mediaType.matches(type)) type.lowercase() else "<invalid>"
    }

    private fun contentLength(headers: Map<String, Collection<String>>): String {
        val value = firstValue(headers, "content-length") ?: return "<missing>"
        return if (value.length in 1..19 && value.all { it in '0'..'9' }) value else "<invalid>"
    }

    private fun cacheStatus(headers: Map<String, Collection<String>>): String {
        val value = firstValue(headers, "cf-cache-status") ?: return "<missing>"
        val normalized = value.uppercase()
        return if (normalized in cacheStatuses) normalized else "<other>"
    }

    private fun presence(
        headers: Map<String, Collection<String>>,
        name: String,
    ): String = if (headers.keys.any { it.equals(name, ignoreCase = true) }) "<present>" else "<missing>"

    private fun headerValue(
        headers: Map<String, Collection<String>>,
        name: String,
    ): String {
        val values =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
                ?: return "<missing>"
        val value = values.firstOrNull() ?: return "<empty>"
        return if (safeValue.matches(value)) value else "<invalid>"
    }
}
