package org.freekode.tp2intervals.infrastructure.platform.intervalsicu.configuration

import com.fasterxml.jackson.annotation.JsonInclude

data class IntervalsConnectionTestResponse(
    val name: String?,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val timezone: String? = null,
)
