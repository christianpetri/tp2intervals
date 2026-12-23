package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import org.slf4j.LoggerFactory

object TrainerRoadConnectionDiagnostics {
    private val log = LoggerFactory.getLogger(TrainerRoadConnectionDiagnostics::class.java)
    private val safeValue = Regex("[A-Za-z0-9._-]{1,128}")

    fun logResponse(
        status: Int,
        headers: Map<String, Collection<String>>,
    ) {
        log.info(
            "TrainerRoad connection test response: status={} cf-mitigated={} cf-ray={}",
            status,
            headerValue(headers, "cf-mitigated"),
            headerValue(headers, "cf-ray"),
        )
    }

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
