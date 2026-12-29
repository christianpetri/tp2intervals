package org.freekode.tp2intervals.app.workout

import tools.jackson.databind.DatabindException
import config.BaseSpringITConfig
import config.mock.ObjectMapperFactory
import org.assertj.core.api.Assertions.assertThat
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.ScheduledSyncFailureReason
import org.freekode.tp2intervals.app.workout.schedule.ScheduledSyncResult
import org.freekode.tp2intervals.app.workout.schedule.SchedulerTimeZone
import org.freekode.tp2intervals.app.workout.schedule.WorkoutScheduledJob
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestEntity
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestRepository
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class WorkoutJobSchedulerIT : BaseSpringITConfig() {
    private fun mockService(): WorkoutService {
        val service = mock(WorkoutService::class.java)
        org.mockito.Mockito
            .doAnswer { invocation ->
                invocation.getArgument<() -> CopyWorkoutsResponse?>(0).invoke()
            }.`when`(service)
            .runScheduled(org.mockito.ArgumentMatchers.any<() -> CopyWorkoutsResponse?>() ?: { null })
        return service
    }

    @Autowired
    lateinit var workoutScheduledJob: WorkoutScheduledJob

    @Autowired
    lateinit var scheduleRequestRepository: ScheduleRequestRepository

    @Test
    fun `calendar feed job stops when the feed or destination account changes`() {
        val service = mockService()
        var saved: ScheduleRequestEntity? = null
        val repository =
            mock(ScheduleRequestRepository::class.java) { invocation ->
                when (invocation.method.name) {
                    "save" -> invocation.getArgument<ScheduleRequestEntity>(0).also { saved = it }
                    else ->
                        org.mockito.Answers.RETURNS_DEFAULTS
                            .answer(invocation)
                }
            }
        val mapper = ObjectMapperFactory.objectMapper()
        val job = WorkoutScheduledJob(service, repository, mapper)
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD_CALENDAR,
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
                mirrorByTrainerRoadId = true,
                allowUnidentifiedSourceRemoval = true,
                intervalMinutes = 60,
            )
        `when`(repository.findAll()).thenReturn(emptyList())
        `when`(service.calendarFeedAccounts(Platform.TRAINING_PEAKS))
            .thenReturn("feed-one" to "account-one", "feed-two" to "account-one")
        job.addRequest(request)
        val stored = mapper.readValue(requireNotNull(saved).requestJson, C2CTodayScheduledRequest::class.java)
        assertThat(stored.calendarFeedSourceAccount).isEqualTo("feed-one")
        assertThat(stored.calendarFeedTargetAccount).isEqualTo("account-one")
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, requireNotNull(saved).requestJson)))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)

        job.job()

        org.mockito.Mockito
            .verify(service, org.mockito.Mockito.never())
            .copyWorkoutsC2C(stored.forToday())
    }

    @Test
    fun `scheduled job uses resolved timezone for its calendar date`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val zoneResolver = mock(SchedulerTimeZone::class.java)
        val zone = ZoneId.of("Pacific/Kiritimati")
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.TRAINING_PEAKS,
                intervalMinutes = 60,
            )
        `when`(zoneResolver.resolve(request, false)).thenReturn(zone)
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        val today = LocalDate.now(zone)
        val calendarRequest = request.forToday(today)
        `when`(service.copyWorkoutsC2C(calendarRequest)).thenReturn(
            CopyWorkoutsResponse(0, 0, today, today, ExternalData.empty()),
        )

        WorkoutScheduledJob(service, repository, mapper, zoneResolver).job()

        verify(service).copyWorkoutsC2C(calendarRequest)
    }

    @Test
    fun `scheduled result is stored without recreating a deleted job`() {
        val saved = scheduleRequestRepository.save(ScheduleRequestEntity("""{"test":true}"""))
        val id = requireNotNull(saved.id)
        assertThat(scheduleRequestRepository.updateLastResult(id, """{"failed":false}""")).isEqualTo(1)
        assertThat(scheduleRequestRepository.findById(id).orElseThrow().lastResultJson).isEqualTo("""{"failed":false}""")
        scheduleRequestRepository.deleteById(id)
        assertThat(scheduleRequestRepository.updateLastResult(id, """{"failed":true}""")).isEqualTo(0)
        assertThat(scheduleRequestRepository.findById(id)).isEmpty
    }

    @Test
    fun `attempt claim persists and respects interval boundary`() {
        val saved = scheduleRequestRepository.save(ScheduleRequestEntity("""{"test":true}"""))
        val id = requireNotNull(saved.id)
        try {
            assertThat(scheduleRequestRepository.claimDueAttempt(id, 1_000_000, 820_000)).isEqualTo(1)
            assertThat(scheduleRequestRepository.claimDueAttempt(id, 1_179_999, 999_999)).isZero()
            assertThat(scheduleRequestRepository.claimDueAttempt(id, 1_180_000, 1_000_000)).isEqualTo(1)
            assertThat(scheduleRequestRepository.findById(id).orElseThrow().lastAttemptAt).isEqualTo(1_180_000)
        } finally {
            scheduleRequestRepository.deleteById(id)
        }
    }

    @Test
    fun `interval defaults for old requests and rejects invalid values`() {
        val mapper = ObjectMapperFactory.objectMapper()
        val json = """{"types":["BIKE"],"skipSynced":true,"sourcePlatform":"INTERVALS","targetPlatform":"TRAINING_PEAKS"}"""
        val request = mapper.readValue(json, C2CTodayScheduledRequest::class.java)
        assertThat(request.intervalMinutes).isNull()
        assertThat(
            mapper.readValue(json.dropLast(1) + ""","intervalMinutes":60}""", C2CTodayScheduledRequest::class.java).intervalMinutes,
        ).isEqualTo(60)
        assertThrows(DatabindException::class.java) {
            mapper.readValue(json.dropLast(1) + ""","intervalMinutes":3.5}""", C2CTodayScheduledRequest::class.java)
        }
        for (invalid in listOf(2, 1441)) {
            assertThrows(IllegalArgumentException::class.java) { workoutScheduledJob.addRequest(request.copy(intervalMinutes = invalid)) }
        }
    }

    @Test
    fun `failed attempts use the configured interval and are not immediately retried`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.INTERVALS,
                Platform.TRAINING_PEAKS,
                intervalMinutes = 60,
            )
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1, 0)
        org.mockito.Mockito
            .doThrow(IllegalStateException("test failure"))
            .`when`(service)
            .copyWorkoutsC2C(request.forToday())

        val job = WorkoutScheduledJob(service, repository, mapper)
        job.job()
        job.job()

        verify(service, org.mockito.Mockito.times(1)).copyWorkoutsC2C(request.forToday())
        val claims =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .filter { it.method.name == "claimDueAttempt" }
        assertThat(claims).hasSize(2)
        assertThat((claims[0].arguments[1] as Long) - (claims[0].arguments[2] as Long)).isEqualTo(3_600_000)
        val saved =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single { it.method.name == "updateLastResult" }
        assertThat(mapper.readValue(saved.arguments[1] as String, ScheduledSyncResult::class.java).failed).isTrue()
    }

    @Test
    fun `new schedules default by direction while preserving explicit intervals`() {
        val service = mock(WorkoutService::class.java)
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val job = WorkoutScheduledJob(service, repository, mapper)
        val request = C2CTodayScheduledRequest(listOf(TrainingType.BIKE), true, Platform.TRAINING_PEAKS, Platform.INTERVALS)
        job.addRequest(request)
        job.addRequest(request.copy(sourcePlatform = Platform.INTERVALS, targetPlatform = Platform.TRAINING_PEAKS))
        job.addRequest(request.copy(sourcePlatform = Platform.TRAINER_ROAD, targetPlatform = Platform.TRAINING_PEAKS))
        job.addRequest(request.copy(intervalMinutes = 30))
        val intervals =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .filter { it.method.name == "save" }
                .map {
                    mapper
                        .readValue(
                            (it.arguments[0] as ScheduleRequestEntity).requestJson,
                            C2CTodayScheduledRequest::class.java,
                        ).intervalMinutes
                }
        assertThat(intervals).containsExactly(60, 60, 3, 30)
    }

    @Test
    fun `copy once scheduling requires an unchanged preview and persists approved accounts`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val job = WorkoutScheduledJob(service, repository, mapper)
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                intervalMinutes = 60,
            )
        val today = LocalDate.now()
        val response = CopyWorkoutsResponse(0, 0, today, today, ExternalData.empty())
        val snapshot = CopyOnceService.ScheduledPreview(response, "tp-account", "icu-account", "Europe/Zurich")
        `when`(service.previewScheduledCopyOnce(request)).thenReturn(snapshot)

        assertThrows(PlatformException::class.java) { job.addRequest(request) }
        val first = job.previewCopyOnce(request)
        assertThrows(PlatformException::class.java) {
            job.addRequest(request.copy(intervalMinutes = 30, copyOncePreviewToken = first.token))
        }
        val second = job.previewCopyOnce(request)
        `when`(service.previewScheduledCopyOnce(request)).thenReturn(snapshot.copy(targetAccount = "another-account"))
        assertThrows(PlatformException::class.java) {
            job.addRequest(request.copy(copyOncePreviewToken = second.token))
        }
        `when`(service.previewScheduledCopyOnce(request)).thenReturn(snapshot)
        val confirmed = job.previewCopyOnce(request)
        job.addRequest(request.copy(copyOncePreviewToken = confirmed.token))
        assertThrows(PlatformException::class.java) { job.addRequest(request.copy(copyOncePreviewToken = confirmed.token)) }

        val saved =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single { it.method.name == "save" }
        val savedRequest = mapper.readValue((saved.arguments[0] as ScheduleRequestEntity).requestJson, C2CTodayScheduledRequest::class.java)
        assertThat(savedRequest.copyOnceSourceAccount).isEqualTo("tp-account")
        assertThat(savedRequest.copyOnceTargetAccount).isEqualTo("icu-account")
        assertThat(savedRequest.copyOncePreviewToken).isNull()
        assertThat(savedRequest.copyOncePolicyVersion).isEqualTo(1)
    }

    @Test
    fun `copy once preview changes and unapproved stored jobs fail closed`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val job = WorkoutScheduledJob(service, repository, mapper)
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.INTERVALS,
                Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                intervalMinutes = 60,
            )
        val today = LocalDate.now()
        val snapshot =
            CopyOnceService.ScheduledPreview(
                CopyWorkoutsResponse(0, 0, today, today, ExternalData.empty()),
                "icu",
                "tp",
                "Europe/Zurich",
            )
        `when`(service.previewScheduledCopyOnce(request)).thenReturn(snapshot)
        val preview = job.previewCopyOnce(request)
        val skipped = SkippedSyncWorkout(today, "Workout", null, emptyList(), SkippedSyncReason.COPY_ONCE_UNCERTAIN)
        `when`(service.previewScheduledCopyOnce(request)).thenReturn(
            snapshot.copy(response = snapshot.response.copy(skipped = 1, skippedWorkouts = listOf(skipped))),
        )
        assertThrows(PlatformException::class.java) { job.addRequest(request.copy(copyOncePreviewToken = preview.token)) }
        verify(repository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any(ScheduleRequestEntity::class.java))

        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        job.job()
        verify(service, org.mockito.Mockito.never()).executeScheduledCopyOnce(request)
        val result =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single { it.method.name == "updateLastResult" }
        assertThat(mapper.readValue(result.arguments[1] as String, ScheduledSyncResult::class.java).failed).isTrue()
    }

    @Test
    fun `previously approved copy once schedules require reapproval for the new policy`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                copyOnceSourceAccount = "tp",
                copyOnceTargetAccount = "icu",
            )
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)

        WorkoutScheduledJob(service, repository, mapper).job()

        verify(service, org.mockito.Mockito.never()).executeScheduledCopyOnce(request)
        val saved =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single { it.method.name == "updateLastResult" }
        val result = mapper.readValue(saved.arguments[1] as String, ScheduledSyncResult::class.java)
        assertThat(result.failed).isTrue()
        assertThat(result.failureReason).isEqualTo(ScheduledSyncFailureReason.COPY_ONCE_REAPPROVAL_REQUIRED)
    }

    @Test
    fun `scheduled copy once records skips for review`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                intervalMinutes = 60,
                copyOnceSourceAccount = "tp",
                copyOnceTargetAccount = "icu",
                copyOncePolicyVersion = 1,
            )
        val today = LocalDate.now()
        val skipped = SkippedSyncWorkout(today, "Workout", null, emptyList(), SkippedSyncReason.COPY_ONCE_MISSING)
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        `when`(service.executeScheduledCopyOnce(request)).thenReturn(
            CopyWorkoutsResponse(0, 0, today, today, ExternalData.empty(), skipped = 1, skippedWorkouts = listOf(skipped)),
        )
        WorkoutScheduledJob(service, repository, mapper).job()
        val result =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single { it.method.name == "updateLastResult" }
        assertThat(
            mapper.readValue(result.arguments[1] as String, ScheduledSyncResult::class.java).skippedWorkouts,
        ).containsExactly(skipped)
    }

    @Test
    fun `pending copies from earlier dates remain visible after a successful scheduled run`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                copyOnceSourceAccount = "tp",
                copyOnceTargetAccount = "icu",
                copyOncePolicyVersion = 1,
            )
        val today = LocalDate.now()
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        `when`(service.executeScheduledCopyOnce(request)).thenReturn(CopyWorkoutsResponse(0, 0, today, today, ExternalData.empty()))
        `when`(service.pendingScheduledCopyOnce(request)).thenReturn(2)
        WorkoutScheduledJob(service, repository, mapper).job()
        val saved =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single { it.method.name == "updateLastResult" }
        val result = mapper.readValue(saved.arguments[1] as String, ScheduledSyncResult::class.java)
        assertThat(result.failed).isFalse()
        assertThat(result.pendingCopyOnceOperations).isEqualTo(2)
    }

    @Test
    fun `legacy scheduled copy without skip is rejected and existing jobs do not execute`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                false,
                Platform.INTERVALS,
                Platform.TRAINING_PEAKS,
            )
        val job = WorkoutScheduledJob(service, repository, mapper)
        assertThrows(IllegalArgumentException::class.java) { job.addRequest(request) }
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        job.job()
        verify(service, org.mockito.Mockito.never()).copyWorkoutsC2C(request.forToday())
        val saved =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single { it.method.name == "updateLastResult" }
        assertThat(mapper.readValue(saved.arguments[1] as String, ScheduledSyncResult::class.java).failed).isTrue()
    }

    @Test
    fun `real scheduler waits for manual sync and a deleted queued job does not run`() {
        for (deleteWhileQueued in listOf(false, true)) {
            val source = mock(WorkoutRepository::class.java)
            val target = mock(WorkoutRepository::class.java)
            `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
            `when`(target.platform()).thenReturn(Platform.INTERVALS)
            val service = WorkoutService(listOf(source, target), emptyList())
            val repository = mock(ScheduleRequestRepository::class.java)
            val mapper = ObjectMapperFactory.objectMapper()
            val today = LocalDate.now()
            val scheduled =
                C2CTodayScheduledRequest(
                    listOf(TrainingType.BIKE),
                    true,
                    Platform.TRAINER_ROAD,
                    Platform.INTERVALS,
                    trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
                )
            val workout =
                Workout(
                    WorkoutDetails(TrainingType.BIKE, "Workout", null, null, null, ExternalData.empty().withTrainerRoad("1")),
                    today,
                    null,
                )
            `when`(source.getTrainerRoadReconciliationSource(today, today))
                .thenReturn(TrainerRoadReconciliationSource(listOf(workout), emptyList()))
            val existing = AtomicReference<Workout?>(null)
            `when`(target.getWorkoutsForReconciliation(today, today)).thenAnswer { listOfNotNull(existing.get()) }
            val writing = CountDownLatch(1)
            val release = CountDownLatch(1)
            val foundJob = CountDownLatch(1)
            val deleted = AtomicBoolean(false)
            val created = AtomicInteger()
            org.mockito.Mockito
                .doAnswer { invocation ->
                    if (invocation.getArgument<List<Workout>>(0).isNotEmpty()) {
                        writing.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        created.incrementAndGet()
                        existing.set(
                            workout.copy(
                                details =
                                    workout.details.copy(
                                        externalData =
                                            workout.details.externalData.withIntervals("10"),
                                    ),
                            ),
                        )
                    }
                    null
                }.`when`(target)
                .saveTrainerRoadWorkoutsToCalendar(org.mockito.ArgumentMatchers.anyList())
            `when`(repository.findAll()).thenAnswer {
                foundJob.countDown()
                listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(scheduled)))
            }
            `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenAnswer { if (deleted.get()) 0 else 1 }
            org.mockito.Mockito
                .doAnswer {
                    deleted.set(true)
                    null
                }.`when`(repository)
                .deleteById(1)
            val job = WorkoutScheduledJob(service, repository, mapper)
            val executor = Executors.newFixedThreadPool(2)
            try {
                val manual = executor.submit<CopyWorkoutsResponse> { service.copyWorkoutsC2C(scheduled.forToday()) }
                assertThat(writing.await(5, TimeUnit.SECONDS)).isTrue()
                val recurring = executor.submit { job.job() }
                assertThat(foundJob.await(5, TimeUnit.SECONDS)).isTrue()
                if (deleteWhileQueued) job.deleteRequest(1)
                verify(repository, org.mockito.Mockito.never()).claimDueAttempt(anyInt(), anyLong(), anyLong())
                release.countDown()
                assertThat(manual.get(5, TimeUnit.SECONDS).copied).isEqualTo(1)
                recurring.get(5, TimeUnit.SECONDS)
                assertThat(created.get()).isEqualTo(1)
                verify(target, org.mockito.Mockito.times(if (deleteWhileQueued) 1 else 2))
                    .saveTrainerRoadWorkoutsToCalendar(org.mockito.ArgumentMatchers.anyList())
                if (deleteWhileQueued) {
                    verify(repository, org.mockito.Mockito.never()).updateLastResult(anyInt(), org.mockito.ArgumentMatchers.anyString())
                } else {
                    val saved =
                        org.mockito.Mockito
                            .mockingDetails(repository)
                            .invocations
                            .single { it.method.name == "updateLastResult" }
                    assertThat(mapper.readValue(saved.arguments[1] as String, ScheduledSyncResult::class.java).failed).isFalse()
                }
            } finally {
                release.countDown()
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun `deleting an active scheduled job lets its provider write finish`() {
        val source = mock(WorkoutRepository::class.java)
        val target = mock(WorkoutRepository::class.java)
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(target.platform()).thenReturn(Platform.INTERVALS)
        val service = WorkoutService(listOf(source, target), emptyList())
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val today = LocalDate.now()
        val scheduled =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )
        val workout =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Workout", null, null, null, ExternalData.empty().withTrainerRoad("1")),
                today,
                null,
            )
        `when`(source.getTrainerRoadReconciliationSource(today, today))
            .thenReturn(TrainerRoadReconciliationSource(listOf(workout), emptyList()))
        `when`(target.getWorkoutsForReconciliation(today, today)).thenReturn(emptyList())
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(scheduled))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        org.mockito.Mockito
            .doAnswer {
                writing.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                completed.set(true)
                null
            }.`when`(target)
            .saveTrainerRoadWorkoutsToCalendar(org.mockito.ArgumentMatchers.anyList())
        val job = WorkoutScheduledJob(service, repository, mapper)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val running = executor.submit { job.job() }
            assertThat(writing.await(5, TimeUnit.SECONDS)).isTrue()
            job.deleteRequest(1)
            assertThat(completed.get()).isFalse()
            release.countDown()
            running.get(5, TimeUnit.SECONDS)
            assertThat(completed.get()).isTrue()
            verify(repository).deleteById(1)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `concurrent scheduler loops wait for the previous loop to finish`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
            )
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val secondRead = CountDownLatch(1)
        val reads = AtomicInteger()
        `when`(repository.findAll()).thenAnswer {
            if (reads.incrementAndGet() == 2) secondRead.countDown()
            listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request)))
        }
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1, 0)
        `when`(service.copyWorkoutsC2C(request.forToday())).thenAnswer {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            val today = LocalDate.now()
            CopyWorkoutsResponse(0, 0, today, today, ExternalData.empty())
        }
        val job = WorkoutScheduledJob(service, repository, mapper)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit { job.job() }
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()
            val second =
                executor.submit {
                    secondStarted.countDown()
                    job.job()
                }
            assertThat(secondStarted.await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(secondRead.await(300, TimeUnit.MILLISECONDS)).isFalse()
            release.countDown()
            first.get(5, TimeUnit.SECONDS)
            second.get(5, TimeUnit.SECONDS)
            verify(service, org.mockito.Mockito.times(1)).copyWorkoutsC2C(request.forToday())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `scheduled copy once reports an account change without leaking details`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINING_PEAKS,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                intervalMinutes = 60,
                copyOnceSourceAccount = "tp",
                copyOnceTargetAccount = "icu",
                copyOncePolicyVersion = 1,
            )
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(request))))
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        `when`(service.executeScheduledCopyOnce(request)).thenThrow(CopyOnceScheduleAccountChangedException(Platform.TRAINING_PEAKS))
        WorkoutScheduledJob(service, repository, mapper).job()
        val result =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single { it.method.name == "updateLastResult" }
        val saved = mapper.readValue(result.arguments[1] as String, ScheduledSyncResult::class.java)
        assertThat(saved.failed).isTrue()
        assertThat(saved.failureReason).isEqualTo(ScheduledSyncFailureReason.COPY_ONCE_ACCOUNT_CHANGED)
    }

    @Test
    fun `same direction rejects overlapping workout types regardless of interval or mode`() {
        val service = mock(WorkoutService::class.java)
        val repository = mock(ScheduleRequestRepository::class.java)
        val mapper = ObjectMapperFactory.objectMapper()
        val existing =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE, TrainingType.RUN),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
            )
        `when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, mapper.writeValueAsString(existing))))
        val job = WorkoutScheduledJob(service, repository, mapper)

        val error =
            assertThrows(PlatformException::class.java) {
                job.addRequest(
                    existing.copy(
                        types = listOf(TrainingType.RUN),
                        intervalMinutes = 60,
                        trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
                    ),
                )
            }
        assertThat(error.message).contains("RUN")
        verify(repository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any(ScheduleRequestEntity::class.java))
        job.addRequest(existing.copy(types = listOf(TrainingType.SWIM)))
        job.addRequest(existing.copy(targetPlatform = Platform.TRAINING_PEAKS))
        verify(repository, org.mockito.Mockito.times(2)).save(org.mockito.ArgumentMatchers.any(ScheduleRequestEntity::class.java))
    }

    @Test
    fun test() {
        val request =
            C2CTodayScheduledRequest(listOf(TrainingType.BIKE), true, Platform.INTERVALS, Platform.TRAINING_PEAKS)
        workoutScheduledJob.addRequest(request)

        val requests = workoutScheduledJob.getRequests()

        assertThat(requests.isNotEmpty()).isTrue()
        assertThat(requests[0] is ScheduleRequestEntity).isTrue()
    }

    @Test
    fun `mirror schedule without consent is rejected before saving`() {
        val before = workoutScheduledJob.getRequests().size
        val request =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                mirrorByTrainerRoadId = true,
                allowUnidentifiedSourceRemoval = true,
            )

        assertThrows(PlatformException::class.java) { workoutScheduledJob.addRequest(request) }
        assertThat(workoutScheduledJob.getRequests()).hasSize(before)
    }

    @Test
    fun `old destructive schedules stay paused while new mirror schedules run`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        val mapper = ObjectMapperFactory.objectMapper()
        val oldMirror =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )
        val legacy = oldMirror.copy(trainerRoadSyncMode = null, removeStaleTrainerRoad = true)
        val priorPolicy = oldMirror.copy(mirrorByTrainerRoadId = true)
        val allowed = priorPolicy.copy(allowUnidentifiedSourceRemoval = true)
        val addMissing = oldMirror.copy(trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING, allowStaleRemoval = false)
        `when`(repository.findAll()).thenReturn(
            listOf(
                ScheduleRequestEntity(
                    1,
                    """{"types":["BIKE"],"skipSynced":true,"sourcePlatform":"TRAINER_ROAD","targetPlatform":"INTERVALS","trainerRoadSyncMode":"MIRROR","allowStaleRemoval":true}""",
                ),
                ScheduleRequestEntity(2, mapper.writeValueAsString(legacy)),
                ScheduleRequestEntity(3, mapper.writeValueAsString(allowed)),
                ScheduleRequestEntity(4, mapper.writeValueAsString(addMissing)),
                ScheduleRequestEntity(5, mapper.writeValueAsString(priorPolicy)),
            ),
        )
        val today = LocalDate.now()
        `when`(service.copyWorkoutsC2C(allowed.forToday())).thenReturn(
            CopyWorkoutsResponse(0, 0, today, today, ExternalData.empty()),
        )
        `when`(service.copyWorkoutsC2C(addMissing.forToday())).thenReturn(
            CopyWorkoutsResponse(0, 0, today, today, ExternalData.empty()),
        )

        WorkoutScheduledJob(service, repository, mapper).job()

        verify(service, org.mockito.Mockito.never()).copyWorkoutsC2C(legacy.forToday())
        verify(service, org.mockito.Mockito.times(1)).copyWorkoutsC2C(allowed.forToday())
        verify(service).copyWorkoutsC2C(addMissing.forToday())
        for (id in 1..5) {
            val saved =
                org.mockito.Mockito
                    .mockingDetails(repository)
                    .invocations
                    .single {
                        it.method.name == "updateLastResult" && it.arguments[0] == id
                    }.arguments[1] as String
            assertThat(mapper.readValue(saved, ScheduledSyncResult::class.java).failed).isEqualTo(id <= 2 || id == 5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkoutScheduledJob(service, repository, mapper).addRequest(oldMirror)
        }
    }

    @Test
    fun `invalid and failing jobs do not prevent subsequent jobs`() {
        val service = mockService()
        val repository = mock(ScheduleRequestRepository::class.java)
        `when`(repository.claimDueAttempt(anyInt(), anyLong(), anyLong())).thenReturn(1)
        val mapper = ObjectMapperFactory.objectMapper()
        val old =
            C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE),
                true,
                Platform.TRAINER_ROAD,
                Platform.INTERVALS,
                refreshSynced = true,
            )
        val valid = C2CTodayScheduledRequest(listOf(TrainingType.BIKE), true, Platform.INTERVALS, Platform.TRAINING_PEAKS)
        `when`(repository.findAll()).thenReturn(
            listOf(
                ScheduleRequestEntity(1, "{invalid"),
                ScheduleRequestEntity(2, mapper.writeValueAsString(old)),
                ScheduleRequestEntity(3, mapper.writeValueAsString(valid)),
            ),
        )
        org.mockito.Mockito
            .doThrow(PlatformException(Platform.INTERVALS, "Unsupported refresh"))
            .`when`(service)
            .copyWorkoutsC2C(old.forToday())
        val today = LocalDate.now()
        val skipped = SkippedSyncWorkout(today, "Workout", "123", listOf("456"), SkippedSyncReason.PROTECTED_EVENT)
        `when`(service.copyWorkoutsC2C(valid.forToday())).thenReturn(
            CopyWorkoutsResponse(
                0,
                0,
                today,
                today,
                ExternalData.empty(),
                skipped = 1,
                unidentifiedActivityDates = listOf(today),
                skippedWorkouts = listOf(skipped),
            ),
        )

        WorkoutScheduledJob(service, repository, mapper).job()

        verify(service).copyWorkoutsC2C(valid.forToday())
        val saved =
            org.mockito.Mockito
                .mockingDetails(repository)
                .invocations
                .single {
                    it.method.name == "updateLastResult" && it.arguments[0] == 3
                }.arguments[1] as String
        val result = mapper.readValue(saved, ScheduledSyncResult::class.java)
        assertThat(result.failed).isFalse()
        assertThat(result.unidentifiedActivityDates).containsExactly(today)
        assertThat(result.skippedWorkouts).containsExactly(skipped)
    }
}
