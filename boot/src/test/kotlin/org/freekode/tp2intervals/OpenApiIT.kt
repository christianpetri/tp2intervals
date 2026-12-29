package org.freekode.tp2intervals

import config.BaseSpringITConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import tools.jackson.databind.json.JsonMapper

class OpenApiIT : BaseSpringITConfig() {
    @Autowired
    lateinit var context: WebApplicationContext

    @Autowired
    lateinit var jsonMapper: JsonMapper

    @Test
    fun `openapi describes sync operations without configuration endpoints`() {
        val response =
            MockMvcBuilders
                .webAppContextSetup(context)
                .build()
                .perform(get("/v3/api-docs"))
                .andExpect(status().isOk)
                .andReturn()
                .response.contentAsString
        val document = jsonMapper.readTree(response)
        val paths = document.path("paths")

        assertTrue(document.path("openapi").asString().startsWith("3."))
        for ((path, method) in listOf(
            "/api/workout/copy-calendar-to-calendar" to "post",
            "/api/workout/copy-calendar-to-calendar/preview" to "post",
            "/api/workout/copy-calendar-to-calendar/calendar-feed/today" to "get",
            "/api/workout/copy-once/default-window" to "get",
            "/api/workout/copy-calendar-to-library" to "post",
            "/api/workout/copy-library-to-library" to "post",
            "/api/workout/find" to "get",
            "/api/workout/copy-calendar-to-calendar/schedule/preview" to "post",
            "/api/workout/copy-calendar-to-calendar/schedule" to "post",
            "/api/workout/copy-calendar-to-calendar/schedule" to "get",
            "/api/workout/copy-calendar-to-calendar/schedule/{id}" to "delete",
            "/api/workout" to "delete",
            "/api/activities/copy" to "post",
            "/api/library-container" to "get",
            "/api/library-container/copy" to "post",
        )) {
            assertTrue(paths.path(path).has(method), "Missing $method $path")
        }
        assertFalse(paths.propertyNames().asSequence().any { it.startsWith("/api/configuration") })

        val requestSchema = document.path("components").path("schemas").path("CopyFromCalendarToCalendarRequest")
        assertEquals(
            "date",
            requestSchema
                .path("properties")
                .path("startDate")
                .path("format")
                .asString(),
        )
        assertTrue(requestSchema.path("properties").has("sourcePlatform"))
        assertTrue(requestSchema.path("properties").has("trainerRoadSyncMode"))
        assertTrue(requestSchema.path("properties").has("expectedActions"))
        val mode = requestSchema.path("properties").path("trainerRoadSyncMode")
        assertTrue(mode.toString().contains("MIRROR"), "Missing sync mode values: $mode")
        val schemas = document.path("components").path("schemas")
        val requiredFields =
            mapOf(
                "CopyFromCalendarToCalendarRequest" to
                    listOf("startDate", "endDate", "types", "skipSynced", "sourcePlatform", "targetPlatform"),
                "CopyActivitiesRequest" to listOf("startDate", "endDate", "types", "sourcePlatform", "targetPlatform"),
                "CopyFromCalendarToLibraryRequest" to
                    listOf("startDate", "endDate", "name", "isPlan", "types", "sourcePlatform", "targetPlatform"),
                "CopyFromLibraryToLibraryRequest" to
                    listOf("workoutExternalData", "targetLibraryContainer", "sourcePlatform", "targetPlatform"),
                "CopyLibraryRequest" to listOf("libraryContainer", "newName", "stepModifier", "sourcePlatform", "targetPlatform"),
                "DeleteWorkoutRequestDTO" to listOf("startDate", "endDate", "platform"),
                "C2CTodayScheduledRequest" to listOf("types", "skipSynced", "sourcePlatform", "targetPlatform"),
            )
        for ((schemaName, fields) in requiredFields) {
            val required = schemas.path(schemaName).path("required").toString()
            for (field in fields) {
                assertTrue(required.contains("\"$field\""), "$schemaName is missing required field $field: $required")
            }
        }
        val calendarRequired = requestSchema.path("required").toString()
        assertFalse(calendarRequired.contains("\"allowStaleRemoval\""), "Defaulted fields must remain optional")
        assertFalse(calendarRequired.contains("\"trainerRoadSyncMode\""), "Nullable fields must remain optional")
    }
}
