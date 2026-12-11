package org.freekode.tp2intervals.app.workout.schedule

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.core.JsonProcessingException
import org.freekode.tp2intervals.app.workout.WorkoutService
import org.freekode.tp2intervals.app.workout.TrainerRoadSyncMode
import org.freekode.tp2intervals.app.workout.SkippedSyncWorkout
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestEntity
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.util.concurrent.TimeUnit
import java.time.LocalDate
import java.time.LocalDateTime

data class ScheduledSyncResult(
    val runAt: LocalDateTime,
    val failed: Boolean,
    val unidentifiedActivityDates: List<LocalDate> = emptyList(),
    val skippedWorkouts: List<SkippedSyncWorkout> = emptyList(),
)

@Service
class WorkoutScheduledJob(
    private val workoutService: WorkoutService,
    private val scheduleRequestRepository: ScheduleRequestRepository,
    private val objectMapper: ObjectMapper
) {
    private val log = LoggerFactory.getLogger(this.javaClass)

    @Synchronized
    fun addRequest(schedulable: Schedulable) {
        val request = if (schedulable is C2CTodayScheduledRequest) {
            val defaultInterval = if (setOf(schedulable.sourcePlatform, schedulable.targetPlatform) ==
                setOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)) 60 else 3
            val normalized = schedulable.copy(intervalMinutes = schedulable.intervalMinutes ?: defaultInterval)
            validateInterval(normalized)
            validateScheduledIdentityPermission(normalized)
            workoutService.validateCalendarRequest(normalized.forToday())
            for (saved in scheduleRequestRepository.findAll()) {
                val existing = try {
                    saved.toSchedulable()
                } catch (e: JsonProcessingException) {
                    log.error("Cannot check scheduled request {} for overlapping workout types", saved.id, e)
                    throw PlatformException(normalized.targetPlatform, "Cannot check existing scheduled jobs. Review the application logs before adding a job.")
                }
                val overlapping = normalized.types.intersect(existing.types.toSet())
                if (existing.sourcePlatform == normalized.sourcePlatform &&
                    existing.targetPlatform == normalized.targetPlatform && overlapping.isNotEmpty()) {
                    throw PlatformException(normalized.targetPlatform,
                        "A job for this direction already schedules these workout types: ${overlapping.joinToString()}. Delete or change the existing job first.")
                }
            }
            normalized
        } else {
            schedulable
        }
        val requestJson = objectMapper.writeValueAsString(request)
        if (scheduleRequestRepository.findByRequestJson(requestJson) != null) throw IllegalArgumentException("Request already exists")
        scheduleRequestRepository.save(ScheduleRequestEntity(requestJson))
    }

    fun getRequests() =
        scheduleRequestRepository.findAll().toList()

    fun deleteRequest(id: Int) {
        scheduleRequestRepository.deleteById(id)
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    fun job() {
        val requests = getRequests()
        for (request in requests) {
            val id = requireNotNull(request.id)
            val scheduled = try {
                request.toSchedulable().also { validateInterval(it) }
            } catch (e: Exception) {
                val now = System.currentTimeMillis()
                try {
                    if (scheduleRequestRepository.claimDueAttempt(id, now, now - TimeUnit.MINUTES.toMillis(3)) == 1) {
                        log.error("Failed to read scheduled request {} ({})", id, e.javaClass.simpleName)
                        scheduleRequestRepository.updateLastResult(id, objectMapper.writeValueAsString(ScheduledSyncResult(LocalDateTime.now(), true)))
                    }
                } catch (saveError: Exception) {
                    log.error("Failed to record invalid scheduled request {} ({})", id, saveError.javaClass.simpleName)
                }
                continue
            }
            val now = System.currentTimeMillis()
            val claimed = try {
                scheduleRequestRepository.claimDueAttempt(id, now, now - TimeUnit.MINUTES.toMillis((scheduled.intervalMinutes ?: 3).toLong()))
            } catch (e: Exception) {
                log.error("Failed to claim scheduled request {} ({})", id, e.javaClass.simpleName)
                continue
            }
            if (claimed != 1) continue
            log.info("Running scheduled sync job {}", id)
            val runAt = LocalDateTime.now()
            val result = try {
                validateScheduledIdentityPermission(scheduled)
                val response = workoutService.copyWorkoutsC2C(scheduled.forToday())
                ScheduledSyncResult(runAt, false, response.unidentifiedActivityDates, response.skippedWorkouts)
            } catch (e: Exception) {
                log.error("Failed to process scheduled request {} (type={}, platform={})",
                    id, e.javaClass.simpleName, (e as? PlatformException)?.platform)
                ScheduledSyncResult(runAt, true)
            }
            try {
                scheduleRequestRepository.updateLastResult(id, objectMapper.writeValueAsString(result))
            } catch (e: Exception) {
                log.error("Failed to save scheduled request result {} ({})", id, e.javaClass.simpleName)
            }
        }
    }

    private fun ScheduleRequestEntity.toSchedulable(): C2CTodayScheduledRequest {
        return objectMapper.readValue(requestJson, C2CTodayScheduledRequest::class.java)
    }

    private fun validateInterval(request: C2CTodayScheduledRequest) {
        require(request.intervalMinutes == null || request.intervalMinutes in 3..1440) { "Sync interval must be between 3 and 1440 minutes" }
    }

    private fun validateScheduledIdentityPermission(request: C2CTodayScheduledRequest) {
        require(request.trainerRoadSyncMode != TrainerRoadSyncMode.COPY_ONCE) {
            "Copy once requires a manual preview and cannot be scheduled"
        }
        require(!request.removeStaleTrainerRoad &&
            (request.trainerRoadSyncMode != TrainerRoadSyncMode.MIRROR ||
                (request.mirrorByTrainerRoadId && request.allowUnidentifiedSourceRemoval))) {
            "Scheduled removal uses an older policy; delete and recreate the job to accept the current Mirror policy"
        }
    }
}
