package config.mock

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.InputStream
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.IntervalsActivityDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.IntervalsApiClient
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.activity.CreateActivityResponseDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.CreateEventRequestDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.CreateWorkoutRequestDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsEventDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.IntervalsEventIdentityDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.EventWriteResponseDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.UpdateEventDescriptionRequestDTO
import org.freekode.tp2intervals.infrastructure.platform.intervalsicu.workout.UpdateCopyOnceNoteRequestDTO
import org.springframework.web.multipart.MultipartFile

class IntervalsApiClientMock(
    objectMapper: ObjectMapper,
    eventsResponse: InputStream
) : IntervalsApiClient {
    private val events: List<IntervalsEventDTO> = objectMapper.readValue(
        eventsResponse,
        object : TypeReference<List<IntervalsEventDTO>>() {}) as List<IntervalsEventDTO>

    override fun createWorkouts(athleteId: String, requests: List<CreateWorkoutRequestDTO>) {
        TODO("Not yet implemented")
    }

    override fun createEvent(athleteId: String, createEventRequestDTO: CreateEventRequestDTO): EventWriteResponseDTO? {
        TODO("Not yet implemented")
    }

    override fun deleteEvent(athleteId: String, eventId: String) {
        TODO("Not yet implemented")
    }

    override fun updateEvent(athleteId: String, eventId: String, request: CreateEventRequestDTO): EventWriteResponseDTO? {
        TODO("Not yet implemented")
    }

    override fun updateEventDescription(athleteId: String, eventId: String, request: UpdateEventDescriptionRequestDTO): EventWriteResponseDTO? {
        TODO("Not yet implemented")
    }

    override fun updateCopyOnceNote(athleteId: String, eventId: String, request: UpdateCopyOnceNoteRequestDTO): EventWriteResponseDTO? {
        TODO("Not yet implemented")
    }

    override fun getEvents(
        athleteId: String,
        startDate: String,
        endDate: String,
        powerRange: Float,
        hrRange: Float,
        paceRange: Float
    ): List<IntervalsEventDTO> = events

    override fun getEventsForReconciliation(athleteId: String, startDate: String, endDate: String): List<IntervalsEventIdentityDTO> =
        events.map {
            IntervalsEventIdentityDTO(it.id, it.name, it.description, it.start_date_local, it.category, it.type, it.moving_time, it.icu_training_load)
        }

    override fun getEventsForCopyOnceDuplicateCheck(
        athleteId: String,
        startDate: String,
        endDate: String,
    ): List<IntervalsEventIdentityDTO> = events.map {
        IntervalsEventIdentityDTO(
            it.id, it.name, it.description, it.start_date_local, it.category, it.type,
            it.moving_time, it.icu_training_load, it.paired_activity_id, it.external_id,
        )
    }


    override fun getActivities(athleteId: String, startDate: String, endDate: String): List<IntervalsActivityDTO> {
        TODO("Not yet implemented")
    }

    override fun createActivity(athleteId: String, name: String, file: MultipartFile): CreateActivityResponseDTO {
        TODO("Not yet implemented")
    }
}
