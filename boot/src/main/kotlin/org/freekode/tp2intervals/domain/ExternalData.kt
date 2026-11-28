package org.freekode.tp2intervals.domain

import java.io.Serializable

private fun Platform.externalDataField(): String = when (this) {
    Platform.TRAINER_ROAD -> "trainerRoadId"
    Platform.TRAINING_PEAKS -> "trainingPeaksId"
    Platform.INTERVALS -> "intervalsId"
    Platform.GENERIC -> "genericId"
}

data class ExternalData(
    val trainingPeaksId: String?,
    val intervalsId: String?,
    val trainerRoadId: String?,
) : Serializable {
    companion object {
        const val externalDataDescriptionSeparator = "//////////"
        private val metadataBlockRegex =
            """\A(?:\r\n|\n|\r)(?:[ \t]*(?:trainingPeaksId|intervalsId|trainerRoadId)=[^\r\n]*(?:\r\n|\n|\r|$))+""".toRegex()

        fun empty() = ExternalData(null, null, null)

        fun trainerRoadIdsInDescription(description: String?): Set<String> =
            idsInDescription(Platform.TRAINER_ROAD, description)
                .filter { (it.toLongOrNull() ?: 0) > 0 }
                .toSet()

        fun idsInDescription(platform: Platform, description: String?): Set<String> {
            val field = platform.externalDataField()
            return description.orEmpty().split(externalDataDescriptionSeparator).drop(1)
                .flatMap { it.lines() }
                .map { it.trim().split("=", limit = 2) }
                .filter { it.size == 2 && it[0] == field && it[1].isNotBlank() }
                .map { it[1] }
                .toSet()
        }

        fun hasAmbiguousMetadata(description: String?): Boolean {
            val fields = description.orEmpty().substringAfter(externalDataDescriptionSeparator, "").lines()
                .map { it.trim().split("=", limit = 2) }
                .filter { it.size == 2 && it[0] in setOf("trainingPeaksId", "intervalsId", "trainerRoadId") }
                .groupBy({ it[0] }, { it[1] })
            return fields.values.any { values -> values.any { it.isBlank() } || values.distinct().size > 1 }
        }

    }

    fun withTrainingPeaks(trainingPeaksId: String) = ExternalData(trainingPeaksId, intervalsId, trainerRoadId)

    fun withIntervals(intervalsId: String) = ExternalData(trainingPeaksId, intervalsId, trainerRoadId)

    fun withTrainerRoad(trainerRoadId: String) = ExternalData(trainingPeaksId, intervalsId, trainerRoadId)

    fun hasConflictingTrainerRoadId(other: ExternalData): Boolean =
        !trainerRoadId.isNullOrBlank() && !other.trainerRoadId.isNullOrBlank() && trainerRoadId != other.trainerRoadId

    fun hasClearTrainerRoadId(description: String?): Boolean {
        val id = trainerRoadId ?: return false
        return (id.toLongOrNull() ?: 0) > 0 &&
            hasClearId(Platform.TRAINER_ROAD, description, id)
    }

    fun hasClearId(platform: Platform, description: String?): Boolean =
        hasClearId(platform, description, idFor(platform))

    fun idFor(platform: Platform): String? = when (platform) {
        Platform.TRAINER_ROAD -> trainerRoadId
        Platform.TRAINING_PEAKS -> trainingPeaksId
        Platform.INTERVALS -> intervalsId
        Platform.GENERIC -> null
    }

    fun descriptionWithoutMetadata(description: String): String? {
        val platforms = listOf(Platform.TRAINING_PEAKS, Platform.INTERVALS, Platform.TRAINER_ROAD)
        val markerIds = platforms.flatMap { platform ->
            idsInDescription(platform, description).map { platform to it }
        }
        if (markerIds.isEmpty()) return description
        if (hasAmbiguousMetadata(description) || markerIds.any { (platform, id) ->
                idFor(platform) != id ||
                    !(if (platform == Platform.TRAINER_ROAD) hasClearTrainerRoadId(description)
                      else hasClearId(platform, description))
            }) return null
        val parts = description.split(externalDataDescriptionSeparator, limit = 2)
        val metadata = metadataBlockRegex.find(parts[1]) ?: return null
        val remaining = parts[1].substring(metadata.range.last + 1)
        if (platforms.any { idsInDescription(it, externalDataDescriptionSeparator + remaining).isNotEmpty() }) return null
        return parts[0] + "\n" + remaining
    }

    private fun hasClearId(platform: Platform, description: String?, id: String?): Boolean {
        if (id.isNullOrBlank() || hasAmbiguousMetadata(description)) return false
        val parts = description.orEmpty().split(externalDataDescriptionSeparator)
        if (parts.size != 2) return false
        val field = platform.externalDataField()
        val ids = parts[1].lines().map { it.trim() }
            .filter { it.startsWith("$field=") }
            .map { it.substringAfter("=") }
        return ids.singleOrNull() == id
    }

    fun fromSimpleString(string: String): ExternalData {
        val split = string.split(externalDataDescriptionSeparator)
        if (split.size != 2) {
            return this
        }

        val fields = split[1].trim().lines()
        var externalData = this
        fields.forEach {
            val field = it.trim().split("=", limit = 2)
            if (field.size != 2) return@forEach
            if (field[0] == "trainingPeaksId" && externalData.trainingPeaksId == null) {
                externalData = externalData.withTrainingPeaks(field[1])
            } else if (field[0] == "intervalsId" && externalData.intervalsId == null) {
                externalData = externalData.withIntervals(field[1])
            } else if (field[0] == "trainerRoadId" && externalData.trainerRoadId == null) {
                externalData = externalData.withTrainerRoad(field[1])
            }
        }
        return externalData
    }

    private fun metadataFields(): List<String> {
        val outList = mutableListOf<String>()
        if (trainingPeaksId != null) outList.add("trainingPeaksId=$trainingPeaksId")
        if (intervalsId != null) outList.add("intervalsId=$intervalsId")
        if (trainerRoadId != null) outList.add("trainerRoadId=$trainerRoadId")
        return outList
    }

    fun toSimpleString(): String {
        val fields = metadataFields()
        return externalDataDescriptionSeparator + "\n" + fields.joinToString("\n")
    }

    // Recognize previously generated markers without scheduling formatting-only updates.
    internal fun toLegacySimpleString(): String {
        val simpleString = metadataFields().joinToString(separator = "\n")
        return """
                $externalDataDescriptionSeparator
                $simpleString
            """.trimIndent()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as ExternalData

        if (trainingPeaksId != other.trainingPeaksId) return false
        if (intervalsId != other.intervalsId) return false
        if (trainerRoadId != other.trainerRoadId) return false

        return true
    }

    override fun hashCode(): Int {
        var result = trainingPeaksId?.hashCode() ?: 0
        result = 31 * result + (intervalsId?.hashCode() ?: 0)
        result = 31 * result + (trainerRoadId?.hashCode() ?: 0)
        return result
    }


}
