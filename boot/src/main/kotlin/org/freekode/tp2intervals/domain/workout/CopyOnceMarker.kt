package org.freekode.tp2intervals.domain.workout

import org.freekode.tp2intervals.domain.Platform

data class CopyOnceMarker(
    val source: Platform,
    val sourceId: String,
    val target: Platform,
    val targetAccount: String,
    val targetId: String,
) {
    override fun toString(): String = "tp2i-copy-once:v1:${source.name}:$sourceId:${target.name}:$targetAccount:$targetId"

    companion object {
        private const val PREFIX = "tp2i-copy-once:"
        private val value = Regex("^[A-Za-z0-9_-]+$")

        fun parseDescription(description: String?): List<CopyOnceMarker>? {
            val markers = mutableListOf<CopyOnceMarker>()
            for (line in description.orEmpty().lines().filter { it.trim().startsWith(PREFIX) }) {
                val parts = line.trim().split(":")
                if (parts.size != 7 ||
                    parts[0] != "tp2i-copy-once" ||
                    parts[1] != "v1" ||
                    !value.matches(parts[3]) ||
                    !value.matches(parts[5]) ||
                    !value.matches(parts[6])
                ) {
                    return null
                }
                val source = Platform.entries.singleOrNull { it.name == parts[2] } ?: return null
                val target = Platform.entries.singleOrNull { it.name == parts[4] } ?: return null
                if (setOf(source, target) != setOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)) return null
                markers.add(CopyOnceMarker(source, parts[3], target, parts[5], parts[6]))
            }
            return markers
        }

        fun withoutMarkers(description: String?): String? =
            description?.lines()?.filterNot { it.trim().startsWith(PREFIX) }?.joinToString("\n")

        fun preserveMarkers(
            description: String?,
            targetDescription: String?,
        ): String? {
            val markers = parseDescription(targetDescription) ?: return null
            val existing = parseDescription(description) ?: return null
            val additional = markers.filterNot { it in existing }.distinct()
            return listOfNotNull(description?.takeIf { it.isNotBlank() }, additional.joinToString("\n").takeIf { it.isNotEmpty() })
                .joinToString("\n")
        }
    }
}
