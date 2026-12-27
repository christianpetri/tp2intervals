package org.freekode.tp2intervals.app.workout.schedule

import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import feign.FeignException
import org.freekode.tp2intervals.app.workout.CopyOncePendingException
import org.freekode.tp2intervals.app.workout.CopyOnceScheduleAccountChangedException
import org.freekode.tp2intervals.app.workout.CopyOnceService
import org.freekode.tp2intervals.app.workout.CopyOnceSourceChangedException
import org.freekode.tp2intervals.app.workout.CopyWorkoutsResponse
import org.freekode.tp2intervals.app.workout.SkippedSyncWorkout
import org.freekode.tp2intervals.app.workout.TrainerRoadSyncMode
import org.freekode.tp2intervals.app.workout.WorkoutService
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestEntity
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ScheduledSyncResult(
    val runAt: LocalDateTime,
    val failed: Boolean,
    val unidentifiedActivityDates: List<LocalDate> = emptyList(),
    val skippedWorkouts: List<SkippedSyncWorkout> = emptyList(),
    val failureReason: ScheduledSyncFailureReason? = null,
    val failurePlatform: Platform? = null,
    val providerHttpStatus: Int? = null,
    val pendingCopyOnceOperations: Int = 0,
)

enum class ScheduledSyncFailureReason {
    COPY_ONCE_ACCOUNT_CHANGED,
    COPY_ONCE_SOURCE_CHANGED,
    COPY_ONCE_PENDING,
    COPY_ONCE_FAILED,
    COPY_ONCE_REAPPROVAL_REQUIRED,
}

private const val COPY_ONCE_POLICY_VERSION = 1

private class CopyOnceReapprovalRequiredException(
    platform: Platform,
) : PlatformException(platform, "Copy once behavior changed; delete and recreate the job after a new preview")

data class CopyOnceSchedulePreview(
    val preview: CopyWorkoutsResponse,
    val timezone: String,
    val token: String,
)

@Service
class WorkoutScheduledJob(
    private val workoutService: WorkoutService,
    private val scheduleRequestRepository: ScheduleRequestRepository,
    private val objectMapper: ObjectMapper,
    private val schedulerTimeZone: SchedulerTimeZone? = null,
) {
    private val log = LoggerFactory.getLogger(this.javaClass)

    private data class Approval(
        val request: C2CTodayScheduledRequest,
        val preview: CopyOnceService.ScheduledPreview,
        val expiresAt: Instant,
    )

    private val approvals = mutableMapOf<String, Approval>()
    private val jobStateLock = Any()
    private val jobRunLock = Any()

    @Synchronized
    fun previewCopyOnce(request: C2CTodayScheduledRequest): CopyOnceSchedulePreview {
        require(request.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE) {
            "A Copy once job is required for this preview"
        }
        require(
            request.copyOncePreviewToken == null &&
                request.copyOnceSourceAccount == null &&
                request.copyOnceTargetAccount == null &&
                request.copyOncePolicyVersion == null,
        ) {
            "A new scheduled preview must not contain prior approval"
        }
        val normalized = normalize(request)
        validateInterval(normalized)
        validateScheduledIdentityPermission(normalized)
        val now = Instant.now()
        approvals.entries.removeIf { !it.value.expiresAt.isAfter(now) }
        if (approvals.size >= 64) {
            throw PlatformException(request.sourcePlatform, "Too many pending schedule previews; try again later")
        }
        val preview = workoutService.previewScheduledCopyOnce(normalized)
        val token = UUID.randomUUID().toString()
        approvals[token] = Approval(normalized, preview, Instant.now().plusSeconds(600))
        return CopyOnceSchedulePreview(preview.response, preview.timezone, token)
    }

    private fun normalize(request: C2CTodayScheduledRequest): C2CTodayScheduledRequest {
        val defaultInterval =
            if (setOf(request.sourcePlatform, request.targetPlatform) ==
                setOf(Platform.INTERVALS, Platform.TRAINING_PEAKS)
            ) {
                60
            } else {
                3
            }
        return request.copy(intervalMinutes = request.intervalMinutes ?: defaultInterval)
    }

    @Synchronized
    fun addRequest(schedulable: Schedulable) {
        val request =
            if (schedulable is C2CTodayScheduledRequest) {
                require(
                    schedulable.copyOnceSourceAccount == null &&
                        schedulable.copyOnceTargetAccount == null &&
                        schedulable.copyOncePolicyVersion == null,
                ) {
                    "Calendar accounts for scheduled Copy once are recorded by the server"
                }
                require(schedulable.calendarFeedSourceAccount == null && schedulable.calendarFeedTargetAccount == null) {
                    "Calendar feed accounts are recorded by the server"
                }
                val normalized = normalize(schedulable)
                validateInterval(normalized)
                validateScheduledIdentityPermission(normalized)
                val approved =
                    if (normalized.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE) {
                        val token =
                            normalized.copyOncePreviewToken
                                ?: throw PlatformException(
                                    normalized.sourcePlatform,
                                    "Preview the scheduled Copy once job before creating it",
                                )
                        val approval =
                            approvals.remove(token)
                                ?: throw PlatformException(normalized.sourcePlatform, "The schedule preview expired; preview again")
                        val withoutToken = normalized.copy(copyOncePreviewToken = null)
                        if (!approval.expiresAt.isAfter(Instant.now()) || approval.request != withoutToken) {
                            throw PlatformException(normalized.sourcePlatform, "The schedule or preview changed; preview again")
                        }
                        val current = workoutService.previewScheduledCopyOnce(withoutToken)
                        if (!approval.expiresAt.isAfter(Instant.now()) || current != approval.preview) {
                            throw PlatformException(normalized.sourcePlatform, "The calendar or account changed; preview again")
                        }
                        withoutToken.copy(
                            copyOnceSourceAccount = current.sourceAccount,
                            copyOnceTargetAccount = current.targetAccount,
                            copyOncePolicyVersion = COPY_ONCE_POLICY_VERSION,
                        )
                    } else {
                        require(normalized.copyOncePreviewToken == null) { "A Copy once preview cannot approve another sync mode" }
                        val zone = schedulerTimeZone?.resolve(normalized)
                        val date = if (zone != null) LocalDate.now(zone) else LocalDate.now()
                        workoutService.validateCalendarRequest(normalized.forToday(date))
                        if (normalized.sourcePlatform == Platform.TRAINER_ROAD_CALENDAR) {
                            val (sourceAccount, targetAccount) = workoutService.calendarFeedAccounts(normalized.targetPlatform)
                            normalized.copy(calendarFeedSourceAccount = sourceAccount, calendarFeedTargetAccount = targetAccount)
                        } else {
                            normalized
                        }
                    }
                for (saved in scheduleRequestRepository.findAll()) {
                    val existing =
                        try {
                            saved.toSchedulable()
                        } catch (e: JacksonException) {
                            log.error("Cannot check scheduled request {} for overlapping workout types", saved.id, e)
                            throw PlatformException(
                                normalized.targetPlatform,
                                "Cannot check existing scheduled jobs. Review the application logs before adding a job.",
                            )
                        }
                    val overlapping = normalized.types.intersect(existing.types.toSet())
                    if (existing.sourcePlatform == normalized.sourcePlatform &&
                        existing.targetPlatform == normalized.targetPlatform &&
                        overlapping.isNotEmpty()
                    ) {
                        throw PlatformException(
                            normalized.targetPlatform,
                            "A job for this direction already schedules these workout types: ${overlapping.joinToString()}. Delete or change the existing job first.",
                        )
                    }
                }
                approved
            } else {
                schedulable
            }
        val requestJson = objectMapper.writeValueAsString(request)
        if (scheduleRequestRepository.findByRequestJson(requestJson) != null) throw IllegalArgumentException("Request already exists")
        scheduleRequestRepository.save(ScheduleRequestEntity(requestJson))
    }

    fun getRequests() = scheduleRequestRepository.findAll().toList()

    fun deleteRequest(id: Int) {
        synchronized(jobStateLock) { scheduleRequestRepository.deleteById(id) }
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    fun job() =
        synchronized(jobRunLock) {
            val requests = getRequests()
            for (request in requests) {
                val id = requireNotNull(request.id)
                val scheduled =
                    try {
                        request.toSchedulable().also { validateInterval(it) }
                    } catch (e: Exception) {
                        val now = System.currentTimeMillis()
                        try {
                            if (scheduleRequestRepository.claimDueAttempt(id, now, now - TimeUnit.MINUTES.toMillis(3)) == 1) {
                                log.error("Failed to read scheduled request {} ({})", id, e.javaClass.simpleName)
                                scheduleRequestRepository.updateLastResult(
                                    id,
                                    objectMapper.writeValueAsString(ScheduledSyncResult(LocalDateTime.now(), true)),
                                )
                            }
                        } catch (saveError: Exception) {
                            log.error("Failed to record invalid scheduled request {} ({})", id, saveError.javaClass.simpleName)
                        }
                        continue
                    }
                var runAt: LocalDateTime? = null
                var result =
                    try {
                        val response =
                            workoutService.runScheduled {
                                val claimed =
                                    synchronized(jobStateLock) {
                                        val now = System.currentTimeMillis()
                                        val claimed =
                                            scheduleRequestRepository.claimDueAttempt(
                                                id,
                                                now,
                                                now - TimeUnit.MINUTES.toMillis((scheduled.intervalMinutes ?: 3).toLong()),
                                            ) == 1
                                        if (claimed) {
                                            runAt = LocalDateTime.now()
                                            log.info("Running scheduled sync job {}", id)
                                            validateScheduledIdentityPermission(scheduled, requireBoundAccounts = true)
                                            if (scheduled.sourcePlatform == Platform.TRAINER_ROAD_CALENDAR &&
                                                workoutService.calendarFeedAccounts(scheduled.targetPlatform) !=
                                                (scheduled.calendarFeedSourceAccount to scheduled.calendarFeedTargetAccount)
                                            ) {
                                                throw PlatformException(
                                                    scheduled.sourcePlatform,
                                                    "The calendar feed or destination account changed; recreate the scheduled job.",
                                                )
                                            }
                                        }
                                        claimed
                                    }
                                if (!claimed) {
                                    null
                                } else if (scheduled.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE) {
                                    workoutService.executeScheduledCopyOnce(scheduled)
                                } else {
                                    val zone = schedulerTimeZone?.resolve(scheduled)
                                    val date = if (zone != null) LocalDate.now(zone) else LocalDate.now()
                                    workoutService.copyWorkoutsC2C(scheduled.forToday(date))
                                }
                            }
                        if (response == null) continue
                        ScheduledSyncResult(requireNotNull(runAt), false, response.unidentifiedActivityDates, response.skippedWorkouts)
                    } catch (e: Exception) {
                        if (runAt == null) {
                            log.error("Failed to claim scheduled request {} ({})", id, e.javaClass.simpleName)
                            continue
                        }
                        val reason =
                            when {
                                e is CopyOnceReapprovalRequiredException -> ScheduledSyncFailureReason.COPY_ONCE_REAPPROVAL_REQUIRED
                                e is CopyOnceScheduleAccountChangedException -> ScheduledSyncFailureReason.COPY_ONCE_ACCOUNT_CHANGED
                                e is CopyOnceSourceChangedException -> ScheduledSyncFailureReason.COPY_ONCE_SOURCE_CHANGED
                                e is CopyOncePendingException -> ScheduledSyncFailureReason.COPY_ONCE_PENDING
                                scheduled.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE ->
                                    ScheduledSyncFailureReason.COPY_ONCE_FAILED
                                else -> null
                            }
                        log.error(
                            "Failed to process scheduled request {} (type={}, platform={}, reason={})",
                            id,
                            e.javaClass.simpleName,
                            (e as? PlatformException)?.platform,
                            reason,
                        )
                        val httpStatus =
                            when (e) {
                                is CopyOncePendingException -> e.providerHttpStatus
                                is FeignException -> e.status()
                                else -> null
                            }?.takeIf { it in 100..599 }
                        ScheduledSyncResult(
                            requireNotNull(runAt),
                            true,
                            failureReason = reason,
                            failurePlatform = (e as? PlatformException)?.platform.takeIf { reason != null },
                            providerHttpStatus = httpStatus.takeIf { reason != null },
                        )
                    }
                if (scheduled.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE &&
                    !scheduled.copyOnceSourceAccount.isNullOrBlank() &&
                    !scheduled.copyOnceTargetAccount.isNullOrBlank()
                ) {
                    result =
                        try {
                            result.copy(pendingCopyOnceOperations = workoutService.pendingScheduledCopyOnce(scheduled))
                        } catch (e: Exception) {
                            log.error(
                                "Failed to check pending Copy once operations for scheduled request {} ({})",
                                id,
                                e.javaClass.simpleName,
                            )
                            result.copy(failed = true, failureReason = ScheduledSyncFailureReason.COPY_ONCE_FAILED)
                        }
                }
                try {
                    scheduleRequestRepository.updateLastResult(id, objectMapper.writeValueAsString(result))
                } catch (e: Exception) {
                    log.error("Failed to save scheduled request result {} ({})", id, e.javaClass.simpleName)
                }
            }
        }

    private fun ScheduleRequestEntity.toSchedulable(): C2CTodayScheduledRequest =
        objectMapper.readValue(requestJson, C2CTodayScheduledRequest::class.java)

    private fun validateInterval(request: C2CTodayScheduledRequest) {
        require(
            request.intervalMinutes == null || request.intervalMinutes in 3..1440,
        ) { "Sync interval must be between 3 and 1440 minutes" }
    }

    private fun validateScheduledIdentityPermission(
        request: C2CTodayScheduledRequest,
        requireBoundAccounts: Boolean = false,
    ) {
        require(request.trainerRoadSyncMode != null || request.skipSynced) {
            "Scheduled legacy copies must skip existing workouts; delete and recreate the job"
        }
        if (request.trainerRoadSyncMode == TrainerRoadSyncMode.COPY_ONCE) {
            require(request.skipSynced) { "Scheduled Copy once requires skipping already copied workouts" }
            if (requireBoundAccounts) {
                if (request.copyOncePolicyVersion != COPY_ONCE_POLICY_VERSION) {
                    throw CopyOnceReapprovalRequiredException(request.sourcePlatform)
                }
                require(
                    !request.copyOnceSourceAccount.isNullOrBlank() &&
                        !request.copyOnceTargetAccount.isNullOrBlank() &&
                        request.copyOncePreviewToken == null,
                ) {
                    "Scheduled Copy once requires approved calendar accounts; delete and recreate the job"
                }
                if (request.sourcePlatform == Platform.TRAINER_ROAD_CALENDAR && requireBoundAccounts) {
                    require(!request.calendarFeedSourceAccount.isNullOrBlank() && !request.calendarFeedTargetAccount.isNullOrBlank()) {
                        "Scheduled calendar feed sync requires approved accounts; recreate the job"
                    }
                }
            }
        }
        require(
            !request.removeStaleTrainerRoad &&
                (
                    request.trainerRoadSyncMode != TrainerRoadSyncMode.MIRROR ||
                        (request.mirrorByTrainerRoadId && request.allowUnidentifiedSourceRemoval)
                ),
        ) {
            "Scheduled removal uses an older policy; delete and recreate the job to accept the current Mirror policy"
        }
    }
}
