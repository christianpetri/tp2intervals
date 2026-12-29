package org.freekode.tp2intervals.app.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.app.confguration.CopyOnceWindowSettings
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.CopyOnceCalendarNote
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.app.workout.schedule.WorkoutScheduledJob
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestEntity
import org.freekode.tp2intervals.infrastructure.schedule.ScheduleRequestRepository
import config.mock.ObjectMapperFactory
import feign.FeignException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.jdbc.core.JdbcTemplate
import org.sqlite.SQLiteDataSource
import org.mockito.Mockito
import java.lang.management.ManagementFactory
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CopyOnceServiceTest {
    @TempDir
    lateinit var temp: Path
    private lateinit var jdbc: JdbcTemplate
    private val date = LocalDate.of(2026, 12, 8)

    @BeforeEach
    fun setup() {
        jdbc = JdbcTemplate(SQLiteDataSource().apply { url = "jdbc:sqlite:${temp.resolve("test.sqlite")}" })
        jdbc.execute("""
            CREATE TABLE copy_once_records (
              source_platform TEXT NOT NULL, source_account TEXT NOT NULL, source_id TEXT NOT NULL,
              target_platform TEXT NOT NULL, target_account TEXT NOT NULL, state TEXT NOT NULL, target_id TEXT,
              source_date TEXT, last_source_date TEXT, note_state TEXT, note_id TEXT, note_date TEXT, note_description TEXT, note_previous_source_date TEXT,
              UNIQUE (source_platform, source_account, source_id, target_platform, target_account)
            )
        """.trimIndent())
    }

    @Test
    fun `pending count includes copies and notes only for the specified accounts`() {
        jdbc.update("INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state, note_state) VALUES (?, ?, ?, ?, ?, ?, ?)",
            "TRAINING_PEAKS", "tp", "1", "INTERVALS", "icu", "PENDING", null)
        jdbc.update("INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state, note_state) VALUES (?, ?, ?, ?, ?, ?, ?)",
            "TRAINING_PEAKS", "tp", "2", "INTERVALS", "icu", "CONFIRMED", "PENDING")
        jdbc.update("INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state) VALUES (?, ?, ?, ?, ?, ?)",
            "TRAINING_PEAKS", "other", "3", "INTERVALS", "icu", "PENDING")
        jdbc.update("INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state) VALUES (?, ?, ?, ?, ?, ?)",
            "TRAINING_PEAKS", "tp", "4", "INTERVALS", "icu", "CONFIRMED")
        val service = CopyOnceService(emptyList(), jdbc)
        assertEquals(2, service.countPending(Platform.TRAINING_PEAKS, "tp", Platform.INTERVALS, "icu"))
        assertEquals(1, service.countPending(Platform.TRAINING_PEAKS, "other", Platform.INTERVALS, "icu"))
        assertEquals(0, service.countPending(Platform.INTERVALS, "icu", Platform.TRAINING_PEAKS, "tp"))
    }

    @Test
    fun `TrainingPeaks to Intervals duplicate search uses configured range around selected dates`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)

        assertEquals(1, service.preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS)).copied)
        assertEquals(date.minusDays(90) to date.plusDays(90), target.lastCopyOnceSearch)
        assertEquals(
            1,
            service.preview(
                request(Platform.TRAINING_PEAKS, Platform.INTERVALS),
                CopyOnceWindowSettings(30, 60),
            ).copied,
        )
        assertEquals(date.minusDays(30) to date.plusDays(60), target.lastCopyOnceSearch)
    }

    @Test
    fun `TrainingPeaks to Intervals rejects an inverted selected range before searching`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val service = CopyOnceService(listOf(source, target), jdbc)

        assertThrows(PlatformException::class.java) {
            service.preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
                .copy(startDate = date.plusDays(1), endDate = date))
        }
        assertEquals(null, target.lastCopyOnceSearch)
    }

    @Test
    fun `TrainingPeaks to Intervals matches prefixed and legacy raw external IDs and reports date mismatch`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(date = date.plusDays(4)))
        val service = CopyOnceService(listOf(source, target), jdbc)

        val matched = service.preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(0, matched.copied)
        assertEquals(1, matched.alreadySynced)
        assertEquals(date.plusDays(4), matched.matchedWorkouts.single().targetDate)
        assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, matched.skippedWorkouts.single().reason)

        target.workouts.clear()
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "202").copy(intervalsExternalId = "tp2i:v1:tp:101"))
        val prefixed = service.preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(0, prefixed.copied)
        assertEquals(1, prefixed.alreadySynced)

        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "203"))
        val duplicate = service.preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(0, duplicate.copied)
        assertEquals(CopyOnceDestinationCheck.MULTIPLE_MATCHES, duplicate.skippedWorkouts.single().destinationCheck)
        assertEquals(setOf("202", "203"), duplicate.skippedWorkouts.single().intervalsIds.toSet())
    }

    @Test
    fun `TrainingPeaks to Intervals preserves a missing recorded copy`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        jdbc.update(
            "INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state, target_id) VALUES (?, ?, ?, ?, ?, ?, ?)",
            "TRAINING_PEAKS", "tp", "101", "INTERVALS", "icu", "CONFIRMED", "999",
        )
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        val preview = service.preview(request)

        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_MISSING, preview.skippedWorkouts.single().reason)
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals(0, target.createCount)
        assertEquals("CONFIRMED", jdbc.queryForObject("SELECT state FROM copy_once_records", String::class.java))
        assertEquals("999", jdbc.queryForObject("SELECT target_id FROM copy_once_records", String::class.java))
    }

    @Test
    fun `copy once without a source marker uses ledger in both directions`() {
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source-$sourcePlatform").apply { failMarker = true }
            val target = FakeRepository(targetPlatform, "target-$targetPlatform")
            source.workouts.add(workout(sourcePlatform, "101", "Original"))
            val service = CopyOnceService(listOf(source, target), jdbc)
            val request = request(sourcePlatform, targetPlatform).copy(allowCopyOnceSourceWrite = false)
            val preview = service.preview(request)
            assertEquals(1, preview.copied)
            assertEquals("Original", source.workouts.single().details.description)
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records", Int::class.java))
            service.execute(request.copy(expectedActions = preview.previewActions))
            assertEquals(1, target.createCount)
            assertEquals("Original", source.workouts.single().details.description)
            assertEquals("CONFIRMED", jdbc.queryForObject("SELECT state FROM copy_once_records", String::class.java))
            assertEquals(1, service.preview(request).alreadySynced)
            target.workouts.clear()
            val missing = service.preview(request)
            assertEquals(0, missing.copied)
            assertEquals(SkippedSyncReason.COPY_ONCE_MISSING, missing.skippedWorkouts.single().reason)
            service.execute(request.copy(expectedActions = missing.previewActions))
            assertEquals(1, target.createCount)
            jdbc.update("DELETE FROM copy_once_records")
        }
    }

    @Test
    fun `existing match can be recorded without changing the source`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp").apply { failMarker = true }
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)
        val preview = service.preview(request)
        assertEquals(1, preview.alreadySynced)
        assertEquals(0, preview.adopted)
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals("Original", source.workouts.single().details.description)
        assertEquals(1, service.preview(request).alreadySynced)
        assertEquals(0, target.createCount)
    }

    @Test
    fun `matching account-bound source marker and prefixed destination are recorded and survive deletion`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp").apply { failMarker = true }
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(intervalsExternalId = "tp2i:v1:tp:101"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)

        val preview = service.preview(request)
        assertEquals(1, preview.trackedDates)
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals("201", jdbc.queryForObject("SELECT target_id FROM copy_once_records", String::class.java))
        target.workouts.clear()
        val missing = service.preview(request)
        assertEquals(0, missing.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_MISSING, missing.skippedWorkouts.single().reason)
        assertEquals(0, target.createCount)
    }

    @Test
    fun `verified link tracking stops if the source marker changes during preflight`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(intervalsExternalId = "tp2i:v1:tp:101"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)
        val preview = service.preview(request)
        var reads = 0
        source.beforeReconciliation = {
            if (++reads == 2) source.workouts[0] = workout(Platform.TRAINING_PEAKS, "101", "Original")
        }

        assertThrows(PlatformException::class.java) {
            service.execute(request.copy(expectedActions = preview.previewActions))
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records", Int::class.java))
        assertEquals(0, target.createCount)
    }

    @Test
    fun `external ID alone or a marker for another account is not recorded automatically`() {
        for (description in listOf(
            "Original",
            "Original\n${CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "other-account", "201")}",
        )) {
            val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
            val target = FakeRepository(Platform.INTERVALS, "icu")
            source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", description))
            target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(intervalsExternalId = "tp2i:v1:tp:101"))
            val service = CopyOnceService(listOf(source, target), jdbc)
            val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)

            val preview = service.preview(request)
            assertEquals(0, preview.trackedDates)
            service.execute(request.copy(expectedActions = preview.previewActions))
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records", Int::class.java))
        }
    }

    @Test
    fun `verified link tracking stops if destination identity changes during preflight`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(intervalsExternalId = "tp2i:v1:tp:101"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)
        val preview = service.preview(request)
        var reads = 0
        target.beforeReconciliation = {
            if (++reads == 2) target.workouts[0] = target.workouts[0].copy(intervalsExternalId = "tp2i:v1:tp:102")
        }

        assertThrows(PlatformException::class.java) {
            service.execute(request.copy(expectedActions = preview.previewActions))
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records", Int::class.java))
        assertEquals(0, target.createCount)
    }

    @Test
    fun `a destination already recorded for another source requires review`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(intervalsExternalId = "tp2i:v1:tp:101"))
        jdbc.update(
            "INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state, target_id) VALUES (?, ?, ?, ?, ?, ?, ?)",
            "TRAINING_PEAKS",
            "other-account",
            "102",
            "INTERVALS",
            "icu",
            "CONFIRMED",
            "201",
        )
        val service = CopyOnceService(listOf(source, target), jdbc)
        val result = service.preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))

        assertEquals(0, result.trackedDates)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, result.skippedWorkouts.single().reason)
        assertEquals(0, result.copied)
    }

    @Test
    fun `manual preview cannot be used after either account changes`() {
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source")
            val target = FakeRepository(targetPlatform, "target")
            source.workouts.add(workout(sourcePlatform, "101", "Original"))
            val service = CopyOnceService(listOf(source, target), jdbc)
            val request = request(sourcePlatform, targetPlatform)
            val preview = service.preview(request)
            source.account = "different-source"
            assertThrows(PlatformException::class.java) { service.execute(request.copy(expectedActions = preview.previewActions)) }
            source.account = "source"
            target.account = "different-target"
            assertThrows(PlatformException::class.java) { service.execute(request.copy(expectedActions = preview.previewActions)) }
            assertEquals(0, target.createCount)
        }
    }

    @Test
    fun `failed adoption revalidation releases the claim before any provider write`() {
        val source = FakeRepository(Platform.INTERVALS, "icu")
        val target = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        source.workouts.add(workout(Platform.INTERVALS, "101", "Original"))
        target.workouts.add(targetWorkout(Platform.TRAINING_PEAKS, "101", "201"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.INTERVALS, Platform.TRAINING_PEAKS)
        val preview = service.preview(request)
        var reads = 0
        target.beforeReconciliation = {
            if (++reads == 2) target.workouts.clear()
        }
        assertThrows(PlatformException::class.java) {
            service.execute(request.copy(expectedActions = preview.previewActions))
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records", Int::class.java))
        assertEquals(0, target.createCount)
        assertEquals("Original", source.workouts.single().details.description)
    }

    @Test
    fun `pending move note remains visible when its destination is missing`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(copyOnceMoveNotes = true, allowCopyOnceSourceWrite = false)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        jdbc.update("UPDATE copy_once_records SET note_state = 'PENDING', note_id = '301', note_description = 'pending note'")
        target.workouts.clear()
        val before = jdbc.queryForMap("SELECT * FROM copy_once_records")
        for (moveNotes in listOf(false, true)) {
            val current = request.copy(copyOnceMoveNotes = moveNotes)
            val preview = service.preview(current)
            assertEquals(0, preview.copied)
            assertEquals(listOf(SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN),
                preview.skippedWorkouts.map { it.reason })
            service.execute(current.copy(expectedActions = preview.previewActions))
        }
        assertEquals(1, target.createCount)
        assertEquals(before, jdbc.queryForMap("SELECT * FROM copy_once_records"))
    }

    @Test
    fun `pending move note remains visible when a different destination matches`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        jdbc.update("UPDATE copy_once_records SET note_state = 'PENDING'")
        target.workouts.clear()
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "999"))
        for (moveNotes in listOf(false, true)) {
            val preview = service.preview(request.copy(copyOnceMoveNotes = moveNotes))
            assertEquals(0, preview.alreadySynced)
            assertEquals(0, preview.copied)
            assertEquals(
                setOf(SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN, SkippedSyncReason.COPY_ONCE_UNCERTAIN),
                preview.skippedWorkouts.map { it.reason }.toSet(),
            )
            assertTrue(preview.skippedWorkouts.any { "201" in it.intervalsIds })
            assertTrue(preview.previewActions.isEmpty())
        }
    }

    @Test
    fun `a pending move note and missing copy do not cause another copy`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        target.workouts.clear()
        val preview = service.preview(request)
        assertEquals(0, preview.copied)
        jdbc.update("UPDATE copy_once_records SET note_state = 'PENDING', note_id = '301', note_description = 'pending note'")
        val pending = service.preview(request)
        assertTrue(pending.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN })
        service.execute(request.copy(expectedActions = pending.previewActions))
        assertEquals(1, target.createCount)
        assertEquals("PENDING", jdbc.queryForObject("SELECT note_state FROM copy_once_records", String::class.java))
        assertEquals("301", jdbc.queryForObject("SELECT note_id FROM copy_once_records", String::class.java))
        assertEquals("pending note", jdbc.queryForObject("SELECT note_description FROM copy_once_records", String::class.java))
    }

    @Test
    fun `conflicting TrainingPeaks external ID and recorded target require review`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "999")
        source.workouts[0] = workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker")
        target.workouts[0] = target.workouts.single().copy(date = date.plusDays(2))
        val preview = service.preview(request)
        assertEquals(0, preview.copied)
        assertEquals(1, preview.alreadySynced)
        assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, preview.skippedWorkouts.single().reason)
        assertEquals(date.plusDays(2), preview.skippedWorkouts.single().relatedDate)
        target.workouts[0] = target.workouts.single().copy(date = date.plusDays(20))
        assertEquals(date.plusDays(20), service.preview(request).skippedWorkouts.single().relatedDate)
        target.failLookup = true
        val lookupIndependent = service.preview(request)
        assertEquals(1, lookupIndependent.alreadySynced)
        assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, lookupIndependent.skippedWorkouts.single().reason)
        target.failLookup = false
        target.workouts.clear()
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "999").copy(date = date.minusDays(1)))
        val missing = service.preview(request)
        assertEquals(0, missing.alreadySynced)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, missing.skippedWorkouts.single().reason)
        assertEquals(listOf(CopyOncePossibleDestination("999", date.minusDays(1))), missing.skippedWorkouts.single().possibleDestinations)
        assertEquals(1, target.createCount)
    }

    @Test
    fun `missing recorded copies report other unconfirmed matches in both directions`() {
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source")
            val target = FakeRepository(targetPlatform, "target")
            source.workouts.add(workout(sourcePlatform, "101", "Original"))
            val service = CopyOnceService(listOf(source, target), jdbc)
            val request = request(sourcePlatform, targetPlatform).copy(allowCopyOnceSourceWrite = false)
            service.execute(request.copy(expectedActions = service.preview(request).previewActions))
            target.workouts.clear()
            target.workouts.add(targetWorkout(targetPlatform, "101", "999").copy(date = date.plusDays(2)))
            val result = service.preview(request)
            if (sourcePlatform == Platform.TRAINING_PEAKS && targetPlatform == Platform.INTERVALS) {
                assertEquals(0, result.alreadySynced)
                assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, result.skippedWorkouts.single().reason)
                assertEquals(
                    listOf(CopyOncePossibleDestination("999", date.plusDays(2))),
                    result.skippedWorkouts.single().possibleDestinations,
                )
                assertEquals(0, result.copied)
            } else {
                val skipped = result.skippedWorkouts.single()
                assertEquals(SkippedSyncReason.COPY_ONCE_MISSING, skipped.reason)
                assertEquals(listOf(CopyOncePossibleDestination("999", date.plusDays(2))), skipped.possibleDestinations)
                assertEquals(0, result.copied)
                assertEquals(0, result.adopted)
            }
            jdbc.update("DELETE FROM copy_once_records")
        }
    }

    @Test
    fun `known in-range copy on a different date is reported in both directions`() {
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source")
            val target = FakeRepository(targetPlatform, "target")
            val marker = CopyOnceMarker(sourcePlatform, "101", targetPlatform, "target", "201")
            source.workouts.add(workout(sourcePlatform, "101", "Original\n$marker"))
            target.workouts.add(targetWorkout(targetPlatform, "101", "201").copy(date = date.plusDays(1)))
            val result = CopyOnceService(listOf(source, target), jdbc)
                .preview(request(sourcePlatform, targetPlatform).copy(endDate = date.plusDays(2)))
            val skipped = result.skippedWorkouts.single()
            assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, skipped.reason)
            assertEquals(date.plusDays(1), skipped.relatedDate)
            assertEquals(0, result.copied)
            assertEquals(0, result.adopted)
        }
    }

    @Test
    fun `uncertain local-only creation remains pending and is not retried`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp").apply { failMarker = true }
        val target = FakeRepository(Platform.INTERVALS, "icu").apply { failAfterCreate = true }
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)
        assertThrows(PlatformException::class.java) {
            service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        }
        val preview = service.preview(request)
        assertEquals(0, preview.alreadySynced)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
        assertEquals("PENDING", jdbc.queryForObject("SELECT state FROM copy_once_records", String::class.java))
        assertEquals("Original", source.workouts.single().details.description)
        assertEquals(1, target.createCount)
    }

    @Test
    fun `source marker provider failure identifies the source platform and remains pending`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val failure = Mockito.mock(FeignException::class.java)
        Mockito.`when`(failure.status()).thenReturn(403)
        source.markerFailure = failure
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        val error = assertThrows(CopyOncePendingException::class.java) {
            service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        }
        assertEquals(Platform.TRAINING_PEAKS, error.platform)
        assertEquals(403, error.providerHttpStatus)
        assertEquals("PENDING", jdbc.queryForObject("SELECT state FROM copy_once_records", String::class.java))
    }

    @Test
    fun `both directions retain source record and do not recreate a deleted destination`() {
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source-$sourcePlatform")
            val target = FakeRepository(targetPlatform, "target-$targetPlatform")
            source.workouts.add(workout(sourcePlatform, "101", "Original text"))
            val service = CopyOnceService(listOf(source, target), jdbc)
            val request = request(sourcePlatform, targetPlatform)
            val preview = service.preview(request)
            assertEquals(1, preview.copied)
            service.execute(request.copy(expectedActions = preview.previewActions))
            assertEquals(1, target.createCount)
            val marker = CopyOnceMarker.parseDescription(source.workouts.single().details.description)!!.single()
            assertEquals("201", marker.targetId)
            assertTrue(source.workouts.single().details.description!!.startsWith("Original text\n"))
            target.workouts.clear()
            val afterDeletion = service.preview(request)
            assertEquals(0, afterDeletion.copied)
            assertEquals(SkippedSyncReason.COPY_ONCE_MISSING, afterDeletion.skippedWorkouts.single().reason)
            service.execute(request.copy(expectedActions = afterDeletion.previewActions))
            assertEquals(1, target.createCount)
            jdbc.update("DELETE FROM copy_once_records")
            val afterDatabaseLoss = service.preview(request)
            if (sourcePlatform == Platform.TRAINING_PEAKS && targetPlatform == Platform.INTERVALS) {
                assertEquals(0, afterDatabaseLoss.copied)
                assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, afterDatabaseLoss.skippedWorkouts.single().reason)
            } else {
                assertEquals(0, afterDatabaseLoss.copied)
                assertEquals(SkippedSyncReason.COPY_ONCE_MISSING, afterDatabaseLoss.skippedWorkouts.single().reason)
            }
        }
    }

    @Test
    fun `clear existing match is adopted without modifying destination`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        val preview = service.preview(request)
        assertEquals(1, preview.alreadySynced)
        assertEquals(0, preview.adopted)
        assertTrue(preview.previewActions.isEmpty())
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals(0, target.createCount)
        assertEquals("Original", source.workouts.single().details.description)
    }

    @Test
    fun `a reverse sync adopts a confirmed link rather than copying the original again`() {
        val tp = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val icu = FakeRepository(Platform.INTERVALS, "icu")
        tp.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(tp, icu), jdbc)
        val forward = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        service.execute(forward.copy(expectedActions = service.preview(forward).previewActions))
        val reverse = request(Platform.INTERVALS, Platform.TRAINING_PEAKS)
        val preview = service.preview(reverse)
        assertEquals(0, preview.copied)
        assertEquals(1, preview.adopted)
        service.execute(reverse.copy(expectedActions = preview.previewActions))
        assertEquals(0, tp.createCount)
        assertEquals(1, icu.createCount)
    }

    @Test
    fun `reverse link with a conflicting destination identity is skipped`() {
        val tp = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val icu = FakeRepository(Platform.INTERVALS, "icu")
        tp.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(tp, icu), jdbc)
        val forward = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        service.execute(forward.copy(expectedActions = service.preview(forward).previewActions))
        val original = tp.workouts.single()
        tp.workouts[0] = original.copy(details = original.details.copy(
            description = original.details.description + "\n//////////\nintervalsId=999",
            externalData = original.details.externalData.withIntervals("999"),
        ))
        val result = service.preview(request(Platform.INTERVALS, Platform.TRAINING_PEAKS))
        assertEquals(0, result.copied)
        assertEquals(0, result.adopted)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, result.skippedWorkouts.single().reason)
    }

    @Test
    fun `lost creation response leaves a durable pending record and never retries`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu").apply { failAfterCreate = true }
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        val preview = service.preview(request)
        assertThrows(PlatformException::class.java) {
            service.execute(request.copy(expectedActions = preview.previewActions))
        }
        target.workouts.clear()
        val restarted = CopyOnceService(listOf(source, target), jdbc)
        val retry = restarted.preview(request)
        assertEquals(0, retry.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, retry.skippedWorkouts.single().reason)
        restarted.execute(request.copy(expectedActions = retry.previewActions))
        assertEquals(1, target.createCount)
    }

    @Test
    fun `failed source note write retains destination ID and prevents retry`() {
        val source = FakeRepository(Platform.INTERVALS, "icu").apply { failMarker = true }
        val target = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        source.workouts.add(workout(Platform.INTERVALS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.INTERVALS, Platform.TRAINING_PEAKS)
        val preview = service.preview(request)
        assertThrows(PlatformException::class.java) {
            service.execute(request.copy(expectedActions = preview.previewActions))
        }
        val afterFailure = service.preview(request)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, afterFailure.skippedWorkouts.single().reason)
        assertEquals(listOf("201"), afterFailure.skippedWorkouts.single().trainingPeaksIds)
        assertEquals(1, target.createCount)
    }

    @Test
    fun `an account change after creation prevents writing the source record`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        target.afterCreate = { target.account = "other-icu" }
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        val preview = service.preview(request)
        assertThrows(PlatformException::class.java) {
            service.execute(request.copy(expectedActions = preview.previewActions))
        }
        assertEquals("Original", source.workouts.single().details.description)
        assertEquals("PENDING", jdbc.queryForObject("SELECT state FROM copy_once_records", String::class.java))
    }

    @Test
    fun `ambiguous target and malformed source marker are skipped`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "202"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, service.preview(request).skippedWorkouts.single().reason)
        target.workouts.clear()
        source.workouts[0] = workout(Platform.TRAINING_PEAKS, "101", "tp2i-copy-once:invalid")
        val malformedMarker = service.preview(request)
        assertEquals(0, malformedMarker.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, malformedMarker.skippedWorkouts.single().reason)
    }

    @Test
    fun `stale or absent preview cannot create workouts`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        assertThrows(PlatformException::class.java) { service.execute(request) }
        val preview = service.preview(request)
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
        assertThrows(PlatformException::class.java) { service.execute(request.copy(expectedActions = preview.previewActions)) }
        assertEquals(0, target.createCount)
    }

    @Test
    fun `a source marker for another account is not copied into destination notes`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val otherMarker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "other-account", "333")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$otherMarker"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        assertEquals("Original", target.createdDescription)
        assertEquals(2, CopyOnceMarker.parseDescription(source.workouts.single().details.description)!!.size)
    }

    @Test
    fun `known destination date mismatches are reported in both directions`() {
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            for (outside in listOf(date.minusDays(1), date.plusDays(3))) {
                val source = FakeRepository(sourcePlatform, "source-$sourcePlatform")
                val target = FakeRepository(targetPlatform, "target-$targetPlatform")
                val marker = CopyOnceMarker(sourcePlatform, "101", targetPlatform, target.account, "201")
                source.workouts.add(workout(sourcePlatform, "101", "Original\n$marker").copy(date = date.plusDays(1)))
                target.workouts.add(targetWorkout(targetPlatform, "101", "201").copy(date = outside))
                val result = CopyOnceService(listOf(source, target), jdbc)
                    .preview(request(sourcePlatform, targetPlatform).copy(endDate = date.plusDays(2)))
                assertEquals(0, result.copied)
                assertEquals(
                    if (sourcePlatform == Platform.TRAINING_PEAKS && targetPlatform == Platform.INTERVALS)
                        SkippedSyncReason.COPY_ONCE_DATES_DIFFER else SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW,
                    result.skippedWorkouts.single().reason,
                )
                assertEquals(
                    outside,
                    if (sourcePlatform == Platform.TRAINING_PEAKS && targetPlatform == Platform.INTERVALS)
                        result.skippedWorkouts.single().relatedDate else result.skippedWorkouts.single().outsideDate,
                )
            }
        }
    }

    @Test
    fun `unrecorded matches in the search window are reported without changing either calendar`() {
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            for (targetDate in listOf(date.minusDays(14), date.plusDays(16))) {
                val source = FakeRepository(sourcePlatform, "source").apply { failMarker = true }
                val target = FakeRepository(targetPlatform, "target")
                source.workouts.add(workout(sourcePlatform, "101", "Original").copy(date = date.plusDays(1)))
                target.workouts.add(targetWorkout(targetPlatform, "101", "201").copy(date = targetDate))
                val service = CopyOnceService(listOf(source, target), jdbc)
                val request = request(sourcePlatform, targetPlatform).copy(
                    endDate = date.plusDays(2), allowCopyOnceSourceWrite = false,
                )
                val preview = service.preview(request)
                assertEquals(0, preview.copied)
                assertEquals(0, preview.adopted)
                assertEquals(
                    if (sourcePlatform == Platform.TRAINING_PEAKS && targetPlatform == Platform.INTERVALS)
                        SkippedSyncReason.COPY_ONCE_DATES_DIFFER else SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW,
                    preview.skippedWorkouts.single().reason,
                )
                assertEquals(
                    targetDate,
                    if (sourcePlatform == Platform.TRAINING_PEAKS && targetPlatform == Platform.INTERVALS)
                        preview.skippedWorkouts.single().relatedDate else preview.skippedWorkouts.single().outsideDate,
                )
                service.execute(request.copy(expectedActions = preview.previewActions))
                assertEquals(0, target.createCount)
                assertEquals("Original", source.workouts.single().details.description)
                assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records", Int::class.java))
            }
        }
    }

    @Test
    fun `expanded target search does not expand source selection or silently choose duplicate matches`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "102", "Outside").copy(date = date.plusDays(1)))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "202").copy(date = date.plusDays(14)))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "102", "203").copy(date = date.plusDays(1)))
        val preview = CopyOnceService(listOf(source, target), jdbc)
            .preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(0, preview.copied)
        assertEquals(0, preview.adopted)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
        assertEquals("101", preview.skippedWorkouts.single().sourceId)
    }

    @Test
    fun `new outside-window match invalidates a preview before any copy`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)
        val preview = service.preview(request)
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(date = date.plusDays(14)))
        assertThrows(PlatformException::class.java) { service.execute(request.copy(expectedActions = preview.previewActions)) }
        assertEquals(0, target.createCount)
    }

    @Test
    fun `unrecorded copies within the expanded destination search are detected by external ID`() {
        for (targetDate in listOf(date.minusDays(15), date.plusDays(15))) {
            val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
            val target = FakeRepository(Platform.INTERVALS, "icu")
            source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
            target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(date = targetDate))
            val preview = CopyOnceService(listOf(source, target), jdbc)
                .preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
            assertEquals(0, preview.copied)
            assertEquals(1, preview.alreadySynced)
            assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, preview.skippedWorkouts.single().reason)
        }
    }

    @Test
    fun `TrainingPeaks copy once finds events on window boundaries but not beyond them`() {
        for (offset in listOf(-91L, -90L, 90L, 91L)) {
            val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
            val target = FakeRepository(Platform.INTERVALS, "icu")
            source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
            target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(date = date.plusDays(offset)))
            val preview = CopyOnceService(listOf(source, target), jdbc)
                .preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))

            if (offset in -90L..90L) {
                assertEquals(0, preview.copied, "offset $offset")
                assertEquals(1, preview.alreadySynced, "offset $offset")
            } else {
                assertEquals(1, preview.copied, "offset $offset")
                assertEquals(0, preview.alreadySynced, "offset $offset")
            }
        }
    }

    @Test
    fun `known destination moved within the expanded search is matched by external ID`() {
        for (targetDate in listOf(date.minusDays(15), date.plusDays(15))) {
            val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
            val target = FakeRepository(Platform.INTERVALS, "icu")
            val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
            source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker"))
            target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(date = targetDate))
            val preview = CopyOnceService(listOf(source, target), jdbc)
                .preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
            assertEquals(0, preview.copied)
            assertEquals(1, preview.alreadySynced)
            assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, preview.skippedWorkouts.single().reason)
            assertEquals(targetDate, preview.skippedWorkouts.single().relatedDate)
        }
    }

    @Test
    fun `destination search overflow fails explicitly`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val service = CopyOnceService(listOf(source, target), jdbc)
        for (day in listOf(LocalDate.MIN, LocalDate.MAX)) {
            val invalid = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(startDate = day, endDate = day)
            val error = assertThrows(PlatformException::class.java) { service.preview(invalid) }
            assertTrue(error.message!!.contains("Cannot search"))
        }
    }

    @Test
    fun `scheduled copy once detects an unrecorded copy outside today`() {
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp").apply { failMarker = true }
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original").copy(date = today))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(date = today.minusDays(14)))
        val service = WorkoutService(listOf(source, target), emptyList(), CopyOnceService(listOf(source, target), jdbc))
        val request = C2CTodayScheduledRequest(
            listOf(TrainingType.BIKE), true, Platform.TRAINING_PEAKS, Platform.INTERVALS,
            trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            copyOnceSourceAccount = "tp", copyOnceTargetAccount = "icu",
        )
        val result = service.executeScheduledCopyOnce(request)
        assertEquals(1, result.alreadySynced)
        assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, result.skippedWorkouts.single().reason)
        assertEquals(today.minusDays(14), result.skippedWorkouts.single().relatedDate)
        assertEquals(0, target.createCount)
    }

    @Test
    fun `known source outside window is reported without modifying the target`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original").copy(date = date.minusDays(1)))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
        val preview = CopyOnceService(listOf(source, target), jdbc).preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(0, preview.copied)
        assertTrue(preview.skippedWorkouts.isEmpty())
    }

    @Test
    fun `source marker without an external ID match requires review`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu").apply { failLookup = true }
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker"))
        val preview = CopyOnceService(listOf(source, target), jdbc).preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
    }

    @Test
    fun `replacement source with a shared occurrence is reviewed instead of copied`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val original = workout(Platform.TRAINING_PEAKS, "102", "Original")
        source.workouts.add(
            original.copy(
                details = original.details.copy(externalData = original.details.externalData.withTrainerRoadActivity("occurrence-1")),
            ),
        )
        val oldCopy = targetWorkout(Platform.INTERVALS, "101", "201")
        target.workouts.add(
            oldCopy.copy(
                details = oldCopy.details.copy(description = oldCopy.details.description + "\ntrainerRoadActivityId=occurrence-1"),
            ),
        )
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)

        val preview = service.preview(request)
        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
        assertEquals(listOf("201"), preview.skippedWorkouts.single().intervalsIds)
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals(0, target.createCount)
    }

    @Test
    fun `a referenced target outside the window is not copied even without a source record`() {
        val source = FakeRepository(Platform.INTERVALS, "icu")
        val target = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val original = workout(Platform.INTERVALS, "101", "Original")
        source.workouts.add(original.copy(details = original.details.copy(externalData = original.details.externalData.withTrainingPeaks("201"))))
        target.workouts.add(workout(Platform.TRAINING_PEAKS, "201", "Original").copy(date = date.plusDays(2)))
        val preview = CopyOnceService(listOf(source, target), jdbc).preview(request(Platform.INTERVALS, Platform.TRAINING_PEAKS))
        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW, preview.skippedWorkouts.single().reason)
    }

    @Test
    fun `a referenced outside target with conflicting source identity remains uncertain`() {
        val source = FakeRepository(Platform.INTERVALS, "icu")
        val target = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val original = workout(Platform.INTERVALS, "101", "Original")
        source.workouts.add(original.copy(details = original.details.copy(externalData = original.details.externalData.withTrainingPeaks("201"))))
        target.workouts.add(targetWorkout(Platform.TRAINING_PEAKS, "999", "201").copy(date = date.plusDays(2)))
        val preview = CopyOnceService(listOf(source, target), jdbc).preview(request(Platform.INTERVALS, Platform.TRAINING_PEAKS))
        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
    }

    @Test
    fun `reverse marker identifies a source outside the window`() {
        val source = FakeRepository(Platform.INTERVALS, "icu")
        val target = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        source.workouts.add(workout(Platform.INTERVALS, "201", "Original").copy(date = date.minusDays(2)))
        val reverseMarker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        target.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$reverseMarker"))
        val result = CopyOnceService(listOf(source, target), jdbc).preview(request(Platform.INTERVALS, Platform.TRAINING_PEAKS))
        assertEquals(0, result.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_SOURCE_OUTSIDE_WINDOW, result.skippedWorkouts.single().reason)
        assertEquals(date.minusDays(2), result.skippedWorkouts.single().outsideDate)
    }

    @Test
    fun `move note is created once and updated after a later move without changing the copy`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(
            endDate = date.plusDays(5), copyOnceMoveNotes = true, allowCopyOnceSourceWrite = false,
        )
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        val originalCopy = target.workouts.single()
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        val preview = service.preview(request)
        assertEquals(SyncAction.CREATE_MOVE_NOTE, preview.previewActions.single().action)
        assertTrue(preview.skippedWorkouts.none { it.reason == SkippedSyncReason.COPY_ONCE_SOURCE_DATE_CHANGED })
        assertEquals(date, preview.previewActions.single().previousDate)
        assertEquals(date, preview.previewActions.single().targetDate)
        val beforeCheck = Instant.now()
        service.execute(request.copy(expectedActions = preview.previewActions))
        val afterCheck = Instant.now()
        assertEquals(originalCopy, target.workouts.single())
        assertEquals(date.plusDays(1), target.notes.single().date)
        val noteDescription = target.notes.single().description!!
        assertTrue(noteDescription.contains("Existing Intervals.icu copy date: $date"))
        val checkedAt = Instant.parse(noteDescription.substringAfter("\nCopy checked at (UTC): "))
        assertTrue(checkedAt >= beforeCheck && checkedAt <= afterCheck)
        assertEquals(0, service.preview(request).moveNotes)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        assertEquals(0, target.noteUpdateCount)

        val legacyDescription = noteDescription.substringBefore("\nCopy checked at (UTC): ")
            .replace("Previously confirmed source date: $date\n", "")
        target.notes[0] = target.notes.single().copy(description = legacyDescription)
        jdbc.update("UPDATE copy_once_records SET note_description = ?, note_previous_source_date = NULL, last_source_date = NULL", legacyDescription)
        val legacyBaseline = service.preview(request)
        assertEquals(SyncAction.TRACK_COPY_ONCE_DATE, legacyBaseline.previewActions.single().action)
        service.execute(request.copy(expectedActions = legacyBaseline.previewActions))
        assertEquals(0, service.preview(request).moveNotes)

        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(2))
        val next = service.preview(request)
        assertEquals(SyncAction.UPDATE_MOVE_NOTE, next.previewActions.single().action)
        assertTrue(next.skippedWorkouts.none { it.reason == SkippedSyncReason.COPY_ONCE_SOURCE_DATE_CHANGED })
        service.execute(request.copy(expectedActions = next.previewActions))
        assertEquals(1, target.noteCreateCount)
        assertEquals(1, target.noteUpdateCount)
        assertEquals(date.plusDays(2), target.notes.single().date)
        assertTrue(target.notes.single().description!!.contains("Previously confirmed source date: ${date.plusDays(1)}"))
        Instant.parse(target.notes.single().description!!.substringAfter("\nCopy checked at (UTC): "))
        assertEquals(originalCopy, target.workouts.single())
    }

    @Test
    fun `confirmed aligned move becomes the baseline for the next move`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(
            endDate = date.plusDays(2), copyOnceMoveNotes = true, allowCopyOnceSourceWrite = false,
        )
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        target.workouts[0] = target.workouts.single().copy(date = date.plusDays(1))
        val aligned = service.preview(request)
        assertEquals(SyncAction.TRACK_COPY_ONCE_DATE, aligned.previewActions.single().action)
        assertEquals(date, aligned.previewActions.single().previousDate)
        assertEquals(date.plusDays(1), aligned.previewActions.single().targetDate)
        assertEquals(date.toString(), jdbc.queryForObject("SELECT last_source_date FROM copy_once_records", String::class.java))
        service.execute(request.copy(expectedActions = aligned.previewActions))
        assertEquals(date.plusDays(1).toString(), jdbc.queryForObject("SELECT last_source_date FROM copy_once_records", String::class.java))
        assertEquals(0, target.noteCreateCount)

        source.workouts[0] = source.workouts.single().copy(date = date)
        val returned = service.preview(request)
        assertEquals(SyncAction.CREATE_MOVE_NOTE, returned.previewActions.single().action)
        assertEquals(date.plusDays(1), returned.previewActions.single().previousDate)
        assertEquals(date.plusDays(1), returned.previewActions.single().targetDate)
        service.execute(request.copy(expectedActions = returned.previewActions))
        assertEquals(1, target.noteCreateCount)
        assertEquals(date, target.notes.single().date)
        assertTrue(target.notes.single().description!!.contains("Previously confirmed source date: ${date.plusDays(1)}"))
        assertEquals(0, service.preview(request).moveNotes)
    }

    @Test
    fun `existing move note reports when dates match again and updates on a later move`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(
            endDate = date.plusDays(2), copyOnceMoveNotes = true, allowCopyOnceSourceWrite = false,
        )
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        val originalCopy = target.workouts.single()
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))

        source.workouts[0] = source.workouts.single().copy(date = date)
        val resolved = service.preview(request)
        assertEquals(SyncAction.UPDATE_MOVE_NOTE, resolved.previewActions.single().action)
        assertEquals(date, resolved.previewActions.single().targetDate)
        service.execute(request.copy(expectedActions = resolved.previewActions))
        assertEquals(date, target.notes.single().date)
        assertTrue(target.notes.single().description!!.contains("Status: the source and copy are on the same date again."))
        assertEquals(0, service.preview(request).moveNotes)
        assertEquals(originalCopy, target.workouts.single())

        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(2))
        val moved = service.preview(request)
        assertEquals(SyncAction.UPDATE_MOVE_NOTE, moved.previewActions.single().action)
        service.execute(request.copy(expectedActions = moved.previewActions))
        assertTrue(!target.notes.single().description!!.contains("on the same date again"))
        assertEquals(originalCopy, target.workouts.single())
    }

    @Test
    fun `resolved note outside the window is not updated`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(
            endDate = date.plusDays(2), copyOnceMoveNotes = true, allowCopyOnceSourceWrite = false,
        )
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date)

        val preview = service.preview(request.copy(endDate = date))
        assertEquals(0, preview.moveNotes)
        assertTrue(preview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_OUTSIDE_WINDOW })
        assertEquals(0, target.noteUpdateCount)
    }

    @Test
    fun `old links require a confirmed last date rather than guessing from the original date`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(
            endDate = date.plusDays(2), copyOnceMoveNotes = true, allowCopyOnceSourceWrite = false,
        )
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        jdbc.update("UPDATE copy_once_records SET last_source_date = NULL")
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        val baseline = service.preview(request)
        assertEquals(SyncAction.TRACK_COPY_ONCE_DATE, baseline.previewActions.single().action)
        assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, baseline.skippedWorkouts.single().reason)
        assertEquals(0, baseline.moveNotes)
        service.execute(request.copy(expectedActions = baseline.previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(2))
        val moved = service.preview(request)
        assertEquals(SyncAction.CREATE_MOVE_NOTE, moved.previewActions.single().action)
        assertEquals(date.plusDays(1), moved.previewActions.single().previousDate)
    }

    @Test
    fun `tracking a source date requires the copy to remain at the previewed date`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(
            endDate = date.plusDays(2), copyOnceMoveNotes = true, allowCopyOnceSourceWrite = false,
        )
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        jdbc.update("UPDATE copy_once_records SET last_source_date = NULL")
        val preview = service.preview(request)
        target.workouts[0] = target.workouts.single().copy(date = date.plusDays(1))
        assertThrows(PlatformException::class.java) { service.execute(request.copy(expectedActions = preview.previewActions)) }
        assertEquals(null, jdbc.queryForObject("SELECT last_source_date FROM copy_once_records", String::class.java))
    }

    @Test
    fun `missing copy does not produce a move note`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(endDate = date.plusDays(2), copyOnceMoveNotes = true)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        target.workouts.clear()

        val preview = service.preview(request)
        assertEquals(0, preview.copied)
        assertEquals(0, preview.moveNotes)
        assertTrue(preview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_MISSING })
        assertEquals(0, target.noteCreateCount)
    }

    @Test
    fun `move notes are optional and date changes are still shown in preview`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(endDate = date.plusDays(2))
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        val result = service.preview(request)
        assertEquals(0, result.moveNotes)
        assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, result.skippedWorkouts.single().reason)
        assertEquals(0, target.noteCreateCount)
    }

    @Test
    fun `existing link requires confirmed baseline before it can generate a note`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker").copy(date = date.plusDays(1)))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(intervalsExternalId = "tp2i:v1:tp:101"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(endDate = date.plusDays(5), copyOnceMoveNotes = true)
        val preview = service.preview(request)
        assertEquals(SyncAction.TRACK_COPY_ONCE_DATE, preview.previewActions.single().action)
        assertEquals(SkippedSyncReason.COPY_ONCE_DATES_DIFFER, preview.skippedWorkouts.single().reason)
        assertEquals(0, target.noteCreateCount)
        service.execute(request.copy(expectedActions = preview.previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(2))
        assertEquals(SyncAction.CREATE_MOVE_NOTE, service.preview(request).previewActions.single().action)
    }

    @Test
    fun `failed note creation stays pending and is never silently retried`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(endDate = date.plusDays(5), copyOnceMoveNotes = true)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        target.failNoteAfterCreate = true
        val preview = service.preview(request)
        assertThrows(PlatformException::class.java) { service.execute(request.copy(expectedActions = preview.previewActions)) }
        val retry = service.preview(request)
        assertEquals(0, retry.moveNotes)
        assertTrue(retry.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN })
        assertEquals(1, target.noteCreateCount)
    }

    @Test
    fun `edited or out of window note is never overwritten`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(endDate = date.plusDays(5), copyOnceMoveNotes = true)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(2))
        val note = target.notes.single()
        val beforeEdit = service.preview(request)
        target.notes[0] = note.copy(description = "User-edited note")
        assertTrue(service.preview(request).skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN })
        assertThrows(PlatformException::class.java) { service.execute(request.copy(expectedActions = beforeEdit.previewActions)) }
        target.notes[0] = note
        val narrow = request.copy(startDate = date.plusDays(2))
        assertTrue(service.preview(narrow).skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_OUTSIDE_WINDOW })
        assertEquals(0, target.noteUpdateCount)
    }

    @Test
    fun `missing edited or inaccessible notes are reported even without an update`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(endDate = date.plusDays(2), copyOnceMoveNotes = true)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(1))
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        val note = target.notes.single()
        assertTrue(service.preview(request).skippedWorkouts.none { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN })
        target.notes[0] = note.copy(description = "Edited")
        assertTrue(service.preview(request).skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN })
        target.notes.clear()
        assertTrue(service.preview(request).skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN })
        target.notes.add(note)
        target.failNoteLookup = true
        assertTrue(service.preview(request).skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_NOTE_UNCERTAIN })
        target.workouts.clear()
        val missingBoth = service.preview(request)
        assertEquals(0, missingBoth.copied)
        assertTrue(missingBoth.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_MISSING })
        assertEquals(0, target.noteUpdateCount)
    }

    @Test
    fun `default window uses the intervals athlete timezone`() {
        val icu = FakeRepository(Platform.INTERVALS, "icu")
        val window = CopyOnceService(listOf(icu), jdbc).defaultWindow()
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        assertEquals(today.minusDays(14), window.startDate)
        assertEquals(today.plusDays(14), window.endDate)
        assertEquals("Pacific/Honolulu", window.timezone)
    }

    @Test
    fun `scheduled copy once uses athlete today and preserves missing copies in both directions`() {
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source").apply { failMarker = true }
            val target = FakeRepository(targetPlatform, "target")
            source.workouts.add(workout(sourcePlatform, "101", "Original").copy(date = today))
            val service = WorkoutService(listOf(source, target), emptyList(), CopyOnceService(listOf(source, target), jdbc))
            val request = C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE), true, sourcePlatform, targetPlatform,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                copyOnceSourceAccount = "source", copyOnceTargetAccount = "target",
                copyOncePolicyVersion = 1,
            )
            val preview = service.previewScheduledCopyOnce(request)
            assertEquals(today, preview.response.startDate)
            assertEquals(today, preview.response.endDate)
            assertEquals("Pacific/Honolulu", preview.timezone)
            service.executeScheduledCopyOnce(request)
            assertEquals(1, target.createCount)
            assertEquals("Original", source.workouts.single().details.description)
            target.workouts.clear()
            val restarted = WorkoutService(listOf(source, target), emptyList(), CopyOnceService(listOf(source, target), jdbc))
            val afterMissing = restarted.executeScheduledCopyOnce(request)
            assertEquals(SkippedSyncReason.COPY_ONCE_MISSING, afterMissing.skippedWorkouts.single().reason)
            assertEquals(1, target.createCount)
            target.account = "other"
            assertThrows(PlatformException::class.java) { restarted.executeScheduledCopyOnce(request) }
            assertEquals(1, target.createCount)
            jdbc.update("DELETE FROM copy_once_records")
        }
    }

    @Test
    fun `scheduled lost create response remains pending after restart`() {
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp").apply { failMarker = true }
        val target = FakeRepository(Platform.INTERVALS, "icu").apply { failAfterCreate = true }
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original").copy(date = today))
        val request = C2CTodayScheduledRequest(
            listOf(TrainingType.BIKE), true, Platform.TRAINING_PEAKS, Platform.INTERVALS,
            trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
            copyOnceSourceAccount = "tp", copyOnceTargetAccount = "icu",
        )
        val service = WorkoutService(listOf(source, target), emptyList(), CopyOnceService(listOf(source, target), jdbc))
        assertThrows(PlatformException::class.java) { service.executeScheduledCopyOnce(request) }
        val restarted = WorkoutService(listOf(source, target), emptyList(), CopyOnceService(listOf(source, target), jdbc))
        val matched = restarted.executeScheduledCopyOnce(request)
        assertEquals(0, matched.alreadySynced)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, matched.skippedWorkouts.single().reason)
        assertEquals(1, target.createCount)
    }

    @Test
    fun `manual and scheduled copy once serialize in both directions and either order`() {
        fun awaitCalendarLock(blocked: Thread, owner: Thread, method: String) {
            val threads = ManagementFactory.getThreadMXBean()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (true) {
                val info = threads.getThreadInfo(blocked.threadId(), 32)
                if (info != null && info.threadState == Thread.State.BLOCKED &&
                    info.lockOwnerId == owner.threadId() &&
                    info.stackTrace.any { it.className == WorkoutService::class.java.name && it.methodName == method }) {
                    return
                }
                if (!blocked.isAlive || System.nanoTime() >= deadline) {
                    throw AssertionError("Expected $method to wait for the other sync; thread state: $info")
                }
                Thread.sleep(10)
            }
        }

        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            for (scheduledFirst in listOf(false, true)) {
                val source = FakeRepository(sourcePlatform, "source")
                val target = FakeRepository(targetPlatform, "target")
                source.workouts.add(workout(sourcePlatform, "101", "Original").copy(date = today))
                val service = WorkoutService(listOf(source, target), emptyList(), CopyOnceService(listOf(source, target), jdbc))
                val manual = request(sourcePlatform, targetPlatform).copy(
                    startDate = today, endDate = today, allowCopyOnceSourceWrite = false,
                )
                val approved = manual.copy(expectedActions = service.previewTrainerRoadSync(manual).previewActions)
                val scheduled = C2CTodayScheduledRequest(
                    listOf(TrainingType.BIKE), true, sourcePlatform, targetPlatform,
                    trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                    copyOnceSourceAccount = "source", copyOnceTargetAccount = "target",
                    copyOncePolicyVersion = 1,
                )
                val repository = Mockito.mock(ScheduleRequestRepository::class.java)
                val mapper = ObjectMapperFactory.objectMapper()
                val requestJson = mapper.writeValueAsString(scheduled)
                Mockito.`when`(repository.findAll()).thenReturn(listOf(ScheduleRequestEntity(1, requestJson)))
                Mockito.`when`(repository.claimDueAttempt(
                    org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong(),
                )).thenReturn(1)
                val job = WorkoutScheduledJob(service, repository, mapper)
                val writeStarted = CountDownLatch(1)
                val releaseWrite = CountDownLatch(1)
                target.afterCreate = {
                    writeStarted.countDown()
                    check(releaseWrite.await(90, TimeUnit.SECONDS))
                }
                val executor = Executors.newFixedThreadPool(2)
                val firstThread = CompletableFuture<Thread>()
                val waitingThread = CompletableFuture<Thread>()
                try {
                    if (scheduledFirst) {
                        val recurring = executor.submit {
                            firstThread.complete(Thread.currentThread())
                            job.job()
                        }
                        assertTrue(writeStarted.await(30, TimeUnit.SECONDS))
                        val copy = executor.submit<CopyWorkoutsResponse> {
                            waitingThread.complete(Thread.currentThread())
                            service.copyWorkoutsC2C(approved)
                        }
                        awaitCalendarLock(waitingThread.get(30, TimeUnit.SECONDS), firstThread.get(30, TimeUnit.SECONDS), "copyWorkoutsC2C")
                        releaseWrite.countDown()
                        recurring.get(30, TimeUnit.SECONDS)
                        val error = assertThrows(ExecutionException::class.java) { copy.get(30, TimeUnit.SECONDS) }
                        assertTrue(error.cause is PlatformException)
                    } else {
                        val copy = executor.submit<CopyWorkoutsResponse> {
                            firstThread.complete(Thread.currentThread())
                            service.copyWorkoutsC2C(approved)
                        }
                        assertTrue(writeStarted.await(30, TimeUnit.SECONDS))
                        val recurring = executor.submit {
                            waitingThread.complete(Thread.currentThread())
                            job.job()
                        }
                        awaitCalendarLock(waitingThread.get(30, TimeUnit.SECONDS), firstThread.get(30, TimeUnit.SECONDS), "runScheduled")
                        releaseWrite.countDown()
                        assertEquals(1, copy.get(30, TimeUnit.SECONDS).copied)
                        recurring.get(30, TimeUnit.SECONDS)
                    }
                    assertEquals(1, target.createCount)
                    val saved = Mockito.mockingDetails(repository).invocations.single { it.method.name == "updateLastResult" }
                    assertTrue(!mapper.readValue(saved.arguments[1] as String,
                        org.freekode.tp2intervals.app.workout.schedule.ScheduledSyncResult::class.java).failed)
                } finally {
                    releaseWrite.countDown()
                    executor.shutdownNow()
                }
                jdbc.update("DELETE FROM copy_once_records")
            }
        }
    }

    @Test
    fun `scheduled copy stops before claiming a source moved during the run`() {
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source")
            val target = FakeRepository(targetPlatform, "target")
            source.workouts.add(workout(sourcePlatform, "101", "First").copy(date = today))
            source.workouts.add(workout(sourcePlatform, "102", "Second").copy(date = today))
            target.afterCreate = { source.workouts[1] = source.workouts[1].copy(date = today.plusDays(1)) }
            val request = C2CTodayScheduledRequest(
                listOf(TrainingType.BIKE), true, sourcePlatform, targetPlatform,
                trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                copyOnceSourceAccount = "source", copyOnceTargetAccount = "target",
            )
            val service = WorkoutService(listOf(source, target), emptyList(), CopyOnceService(listOf(source, target), jdbc))
            assertThrows(CopyOnceSourceChangedException::class.java) { service.executeScheduledCopyOnce(request) }
            assertEquals(1, target.createCount)
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records WHERE state = 'CONFIRMED'", Int::class.java))
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records WHERE source_id = '102'", Int::class.java))
            jdbc.update("DELETE FROM copy_once_records")
        }
    }

    @Test
    fun `scheduled copy once refuses a preview from a previous athlete day`() {
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original").copy(date = today.minusDays(1)))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(
            startDate = today.minusDays(1), endDate = today.minusDays(1), allowCopyOnceSourceWrite = false,
        )
        val preview = service.previewScheduled(request, "Pacific/Honolulu")
        assertThrows(PlatformException::class.java) { service.executeScheduled(request, preview, "tp", "icu") }
        assertEquals(0, target.createCount)
    }

    private fun request(source: Platform, target: Platform) =
        CopyFromCalendarToCalendarRequest(date, date, listOf(TrainingType.BIKE), true, source, target,
            trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE, allowCopyOnceSourceWrite = true)

    private fun workout(platform: Platform, id: String, description: String): Workout {
        val data = if (platform == Platform.INTERVALS) ExternalData.empty().withIntervals(id)
            else ExternalData.empty().withTrainingPeaks(id)
        return Workout(WorkoutDetails(TrainingType.BIKE, "Workout", description, null, null, data), date, null)
    }

    private fun targetWorkout(platform: Platform, sourceId: String, id: String): Workout {
        val data = if (platform == Platform.INTERVALS) ExternalData.empty().withIntervals(id).withTrainingPeaks(sourceId)
            else ExternalData.empty().withTrainingPeaks(id).withIntervals(sourceId)
        return Workout(
            WorkoutDetails(TrainingType.BIKE, "Destination", data.toSimpleString(), null, null, data),
            date,
            null,
            intervalsExternalId = sourceId.takeIf { platform == Platform.INTERVALS },
        )
    }

    private inner class FakeRepository(private val type: Platform, var account: String) : WorkoutRepository {
        val workouts = mutableListOf<Workout>()
        var lastCopyOnceSearch: Pair<LocalDate, LocalDate>? = null
        var createCount = 0
        var failAfterCreate = false
        var failMarker = false
        var markerFailure: FeignException? = null
        var failLookup = false
        var failNoteLookup = false
        var failNoteAfterCreate = false
        var noteCreateCount = 0
        var noteUpdateCount = 0
        val notes = mutableListOf<CopyOnceCalendarNote>()
        var createdDescription: String? = null
        var afterCreate: () -> Unit = {}
        var beforeReconciliation: () -> Unit = {}
        var beforeLocation: () -> Unit = {}
        override fun platform() = type
        override fun calendarAccountId() = account
        override fun calendarTimeZone(): ZoneId = ZoneId.of("Pacific/Honolulu")
        override fun getWorkoutLocation(id: String): LocalDate? {
            beforeLocation()
            if (failLookup) throw PlatformException(type, "Lookup failed")
            return workouts.singleOrNull { it.details.externalData.idFor(type) == id }?.date
        }
        override fun getCopyOnceNote(id: String): CopyOnceCalendarNote? {
            if (failNoteLookup) throw PlatformException(type, "Note lookup failed")
            return notes.singleOrNull { it.id == id }
        }
        override fun createCopyOnceNote(date: LocalDate, name: String, description: String, externalId: String): String {
            noteCreateCount++
            notes.add(CopyOnceCalendarNote("301", date, name, description, externalId))
            if (failNoteAfterCreate) throw PlatformException(type, "Response lost")
            return "301"
        }
        override fun updateCopyOnceNote(id: String, date: LocalDate, description: String) {
            noteUpdateCount++
            val index = notes.indexOfFirst { it.id == id }
            notes[index] = notes[index].copy(date = date, description = description)
        }
        override fun getWorkoutsForReconciliation(startDate: LocalDate, endDate: LocalDate): List<Workout> {
            beforeReconciliation()
            return workouts.filter { workout -> workout.date?.let { it in startDate..endDate } == true }
        }
        override fun getCopyOnceDestinationEvents(startDate: LocalDate, endDate: LocalDate) : List<org.freekode.tp2intervals.domain.workout.CopyOnceDestinationEvent> {
            lastCopyOnceSearch = startDate to endDate
            return getWorkoutsForReconciliation(startDate, endDate).mapNotNull { workout ->
                val id = workout.details.externalData.intervalsId ?: return@mapNotNull null
                val workoutDate = workout.date ?: return@mapNotNull null
                org.freekode.tp2intervals.domain.workout.CopyOnceDestinationEvent(
                    id,
                    workout.details.name,
                    workoutDate,
                    workout.intervalsExternalId,
                    workout.details.description,
                )
            }
        }
        override fun getOtherWorkoutsForReconciliation(startDate: LocalDate, endDate: LocalDate): List<Workout> =
            error("Copy once must not scan outside the window")
        override fun getWorkoutsForReconciliationSource(startDate: LocalDate, endDate: LocalDate, types: List<TrainingType>) =
            getWorkoutsForReconciliation(startDate, endDate)
        override fun hasExplicitSyncId(workout: Workout, sourcePlatform: Platform) =
            workout.details.externalData.hasClearId(sourcePlatform, workout.details.description)
        override fun validateSyncedWorkouts(sourcePlatform: Platform, workouts: List<Workout>) = Unit
        override fun createCopyOnceWorkout(sourcePlatform: Platform, workout: Workout): String {
            createCount++
            createdDescription = workout.details.description
            workouts.add(targetWorkout(type, requireNotNull(workout.details.externalData.idFor(sourcePlatform)), "201").copy(date = workout.date))
            afterCreate()
            if (failAfterCreate) throw PlatformException(type, "Response lost")
            return "201"
        }
        override fun appendCopyOnceMarker(workout: Workout, marker: CopyOnceMarker) {
            markerFailure?.let { throw it }
            if (failMarker) throw PlatformException(type, "Write failed")
            val index = workouts.indexOfFirst { it.details.externalData.idFor(type) == workout.details.externalData.idFor(type) }
            val current = workouts[index]
            workouts[index] = current.copy(details = current.details.copy(description = current.details.description + "\n" + marker))
        }
        override fun getWorkoutsFromCalendar(startDate: LocalDate, endDate: LocalDate) = getWorkoutsForReconciliation(startDate, endDate)
        override fun getWorkoutsFromLibrary(libraryContainer: LibraryContainer): List<Workout> = error("unused")
        override fun getWorkoutFromLibrary(externalData: ExternalData): Workout = error("unused")
        override fun findWorkoutsFromLibraryByName(name: String): List<WorkoutDetails> = error("unused")
        override fun saveWorkoutsToCalendar(workouts: List<Workout>) = error("unused")
        override fun saveWorkoutsToLibrary(libraryContainer: LibraryContainer, workouts: List<Workout>) = error("unused")
        override fun deleteWorkoutsFromCalendar(startDate: LocalDate, endDate: LocalDate) = error("unused")
    }

    @Test
    fun `move notes never record an unverified existing match`() {
        val wrongAccount = "Original\n${CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "other-account", "201")}"
        val correctAccount = "Original\n${CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")}"
        for ((description, externalId) in listOf(
            "Original" to "101",
            "Original" to "tp2i:v1:tp:101",
            wrongAccount to "101",
            wrongAccount to "tp2i:v1:tp:101",
            correctAccount to "101",
        )) {
            val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
            val target = FakeRepository(Platform.INTERVALS, "icu")
            source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", description))
            target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(intervalsExternalId = externalId))
            val service = CopyOnceService(listOf(source, target), jdbc)
            val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(copyOnceMoveNotes = true)

            val preview = service.preview(request)
            assertEquals(0, preview.copied)
            assertEquals(0, preview.trackedDates)
            assertTrue(preview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_UNCERTAIN })
            service.execute(request.copy(expectedActions = preview.previewActions))
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records", Int::class.java))
            assertEquals(0, target.noteCreateCount)
        }
    }

    @Test
    fun `move notes do not add a second claim for an unverified target`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
        jdbc.update(
            "INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state, target_id) VALUES (?, ?, ?, ?, ?, ?, ?)",
            "TRAINING_PEAKS",
            "other-account",
            "102",
            "INTERVALS",
            "icu",
            "CONFIRMED",
            "201",
        )
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(copyOnceMoveNotes = true)

        val preview = service.preview(request)
        assertEquals(0, preview.trackedDates)
        assertTrue(preview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_UNCERTAIN })
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records WHERE target_id = '201'", Int::class.java))
    }

    @Test
    fun `verified link recording rejects a target claimed during execution`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker"))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201").copy(intervalsExternalId = "tp2i:v1:tp:101"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(copyOnceMoveNotes = true)
        val preview = service.preview(request)
        assertTrue(preview.previewActions.single().recordsCopyOnceLink)
        source.beforeLocation = {
            source.beforeLocation = {}
            jdbc.update(
                "INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state, target_id) VALUES (?, ?, ?, ?, ?, ?, ?)",
                "TRAINING_PEAKS",
                "other-account",
                "102",
                "INTERVALS",
                "icu",
                "CONFIRMED",
                "201",
            )
        }

        assertThrows(PlatformException::class.java) {
            service.execute(request.copy(expectedActions = preview.previewActions))
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM copy_once_records WHERE target_id = '201'", Int::class.java))
    }

    @Test
    fun `fresh ledger behavior depends on source marker and destination availability`() {
        for (markerEnabled in listOf(false, true)) {
            for (destinationState in listOf("present", "missing", "outside")) {
                val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
                val target = FakeRepository(Platform.INTERVALS, "icu")
                source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
                val writer = newLedger("writer-$markerEnabled-$destinationState.sqlite")
                val writingService = CopyOnceService(listOf(source, target), writer)
                val request =
                    request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(
                        allowCopyOnceSourceWrite = markerEnabled,
                        copyOnceMoveNotes = true,
                    )
                writingService.execute(request.copy(expectedActions = writingService.preview(request).previewActions))
                target.workouts[0] = target.workouts.single().copy(intervalsExternalId = "tp2i:v1:tp:101")
                when (destinationState) {
                    "missing" -> target.workouts.clear()
                    "outside" -> target.workouts[0] = target.workouts.single().copy(date = date.plusDays(200))
                }
                val fresh = newLedger("fresh-$markerEnabled-$destinationState.sqlite")
                val recovery = CopyOnceService(listOf(source, target), fresh)
                val preview = recovery.preview(request)
                if (destinationState == "present" && markerEnabled) {
                    assertEquals(1, preview.trackedDates)
                    assertTrue(preview.previewActions.single().recordsCopyOnceLink)
                    recovery.execute(request.copy(expectedActions = preview.previewActions))
                    assertEquals("201", fresh.queryForObject("SELECT target_id FROM copy_once_records", String::class.java))
                    target.workouts.clear()
                    assertTrue(recovery.preview(request).skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_MISSING })
                } else if (markerEnabled || destinationState == "present") {
                    assertEquals(0, preview.copied)
                    assertEquals(0, preview.trackedDates)
                    assertTrue(preview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_UNCERTAIN })
                } else {
                    assertEquals(1, preview.copied)
                }
                assertEquals(1, target.createCount)
            }
        }
    }

    @Test
    fun `fresh ledger recovery in the reverse direction depends on the marker and destination`() {
        for (markerEnabled in listOf(false, true)) {
            for (destinationPresent in listOf(false, true)) {
                val source = FakeRepository(Platform.INTERVALS, "icu")
                val target = FakeRepository(Platform.TRAINING_PEAKS, "tp")
                source.workouts.add(workout(Platform.INTERVALS, "101", "Original"))
                val writer = newLedger("reverse-writer-$markerEnabled-$destinationPresent.sqlite")
                val writingService = CopyOnceService(listOf(source, target), writer)
                val request =
                    request(Platform.INTERVALS, Platform.TRAINING_PEAKS).copy(
                        allowCopyOnceSourceWrite = markerEnabled,
                    )
                writingService.execute(request.copy(expectedActions = writingService.preview(request).previewActions))
                if (!destinationPresent) target.workouts.clear()
                val fresh = newLedger("reverse-fresh-$markerEnabled-$destinationPresent.sqlite")
                val recovery = CopyOnceService(listOf(source, target), fresh)
                val preview = recovery.preview(request)
                when {
                    markerEnabled && destinationPresent -> {
                        assertEquals(0, preview.copied)
                        assertEquals(1, preview.alreadySynced)
                        assertEquals(0, preview.adopted)
                        target.workouts.clear()
                        assertTrue(recovery.preview(request).skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_MISSING })
                    }
                    !markerEnabled && destinationPresent -> {
                        assertEquals(0, preview.copied)
                        assertEquals(1, preview.adopted)
                        recovery.execute(request.copy(expectedActions = preview.previewActions))
                        assertEquals("201", fresh.queryForObject("SELECT target_id FROM copy_once_records", String::class.java))
                        target.workouts.clear()
                        assertTrue(recovery.preview(request).skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_MISSING })
                    }
                    markerEnabled -> {
                        assertEquals(0, preview.copied)
                        assertTrue(preview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_MISSING })
                    }
                    else -> assertEquals(1, preview.copied)
                }
                assertEquals(1, target.createCount)
            }
        }
    }

    @Test
    fun `slow scheduled sync serializes concurrent manual HTTP requests and repeated ticks`() {
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            repeat(2) { iteration ->
                val source = FakeRepository(sourcePlatform, "source")
                val target = FakeRepository(targetPlatform, "target")
                source.workouts.add(workout(sourcePlatform, "101", "Scheduled").copy(date = today))
                target.workouts.add(workout(targetPlatform, "102", "Manual").copy(date = today.plusDays(1)))
                val ledger = newLedger("queue-$sourcePlatform-$iteration.sqlite")
                val copyOnce = CopyOnceService(listOf(source, target), ledger)
                val service = WorkoutService(listOf(source, target), emptyList(), copyOnce)
                val store = FakeScheduleStore()
                val mapper = ObjectMapperFactory.objectMapper()
                val job = WorkoutScheduledJob(service, store.repository, mapper)
                val web = syncWeb(service, copyOnce, job, mapper)
                val scheduled =
                    C2CTodayScheduledRequest(
                        listOf(TrainingType.BIKE),
                        true,
                        sourcePlatform,
                        targetPlatform,
                        trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                        intervalMinutes = 60,
                    )
                approveSchedule(web, mapper, scheduled)
                val overlapping =
                    request(sourcePlatform, targetPlatform).copy(
                        startDate = today,
                        endDate = today,
                        allowCopyOnceSourceWrite = false,
                    )
                val emptyDay = overlapping.copy(startDate = today.plusDays(2), endDate = today.plusDays(2))
                val reverse =
                    request(targetPlatform, sourcePlatform).copy(
                        startDate = today.plusDays(1),
                        endDate = today.plusDays(1),
                        allowCopyOnceSourceWrite = false,
                    )
                val approvedOverlap = approveManual(web, mapper, overlapping)
                val approvedEmpty = approveManual(web, mapper, emptyDay)
                val approvedReverse = approveManual(web, mapper, reverse)
                val writeStarted = CountDownLatch(1)
                val releaseWrite = CountDownLatch(1)
                target.afterCreate = {
                    writeStarted.countDown()
                    check(releaseWrite.await(60, TimeUnit.SECONDS))
                }
                val executor = Executors.newFixedThreadPool(5)
                val jobThread = CompletableFuture<Thread>()
                val manualThreads = List(3) { CompletableFuture<Thread>() }
                val tickThread = CompletableFuture<Thread>()
                try {
                    val scheduledRun =
                        executor.submit {
                            jobThread.complete(Thread.currentThread())
                            job.job()
                        }
                    assertTrue(writeStarted.await(30, TimeUnit.SECONDS))
                    val duringWrite = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar/preview", overlapping)
                    assertEquals(200, duringWrite.status)
                    val pendingPreview = mapper.readValue(duringWrite.contentAsString, CopyWorkoutsResponse::class.java)
                    assertTrue(pendingPreview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_UNCERTAIN })
                    val requests = listOf(approvedOverlap, approvedEmpty, approvedReverse)
                    val manuals =
                        requests.mapIndexed { index, approved ->
                            executor.submit<org.springframework.mock.web.MockHttpServletResponse> {
                                manualThreads[index].complete(Thread.currentThread())
                                postSync(web, mapper, "/api/workout/copy-calendar-to-calendar", approved)
                            }
                        }
                    val repeatedTick =
                        executor.submit {
                            tickThread.complete(Thread.currentThread())
                            job.job()
                        }
                    val owner = jobThread.get(30, TimeUnit.SECONDS)
                    manualThreads.forEach { awaitBlockedBy(it.get(30, TimeUnit.SECONDS), owner, "copyWorkoutsC2C") }
                    awaitBlockedBy(tickThread.get(30, TimeUnit.SECONDS), owner, "job")
                    Thread.sleep(5000)
                    assertTrue(manuals.none { it.isDone })
                    assertTrue(!repeatedTick.isDone)
                    assertEquals(1, target.createCount)
                    assertEquals(0, source.createCount)
                    releaseWrite.countDown()
                    scheduledRun.get(30, TimeUnit.SECONDS)
                    repeatedTick.get(30, TimeUnit.SECONDS)
                    val responses = manuals.map { it.get(30, TimeUnit.SECONDS) }
                    assertEquals(409, responses[0].status)
                    assertTrue(responses[0].contentAsString.contains("current preview"))
                    assertEquals(200, responses[1].status)
                    assertEquals(0, mapper.readValue(responses[1].contentAsString, CopyWorkoutsResponse::class.java).copied)
                    assertEquals(200, responses[2].status)
                    assertEquals(1, mapper.readValue(responses[2].contentAsString, CopyWorkoutsResponse::class.java).copied)
                    assertEquals(1, target.createCount)
                    assertEquals(1, source.createCount)
                    assertEquals(
                        2,
                        ledger.queryForObject("SELECT COUNT(*) FROM copy_once_records WHERE state = 'CONFIRMED'", Int::class.java),
                    )
                    assertEquals(2, store.claims.get())
                    val saved =
                        mapper.readValue(
                            requireNotNull(store.result.get()),
                            org.freekode.tp2intervals.app.workout.schedule.ScheduledSyncResult::class.java,
                        )
                    assertTrue(!saved.failed)
                    assertEquals(0, saved.pendingCopyOnceOperations)
                } finally {
                    releaseWrite.countDown()
                    executor.shutdownNow()
                    assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS))
                }
            }
        }
    }

    @Test
    fun `slow failed scheduled write stays pending and queued manual request cannot duplicate it`() {
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source")
            val target = FakeRepository(targetPlatform, "target").apply { failAfterCreate = true }
            source.workouts.add(workout(sourcePlatform, "101", "Scheduled").copy(date = today))
            val ledger = newLedger("queue-failure-$sourcePlatform.sqlite")
            val copyOnce = CopyOnceService(listOf(source, target), ledger)
            val service = WorkoutService(listOf(source, target), emptyList(), copyOnce)
            val store = FakeScheduleStore()
            val mapper = ObjectMapperFactory.objectMapper()
            val job = WorkoutScheduledJob(service, store.repository, mapper)
            val web = syncWeb(service, copyOnce, job, mapper)
            val scheduled =
                C2CTodayScheduledRequest(
                    listOf(TrainingType.BIKE),
                    true,
                    sourcePlatform,
                    targetPlatform,
                    trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE,
                    intervalMinutes = 60,
                )
            approveSchedule(web, mapper, scheduled)
            val manual =
                request(sourcePlatform, targetPlatform).copy(
                    startDate = today,
                    endDate = today,
                    allowCopyOnceSourceWrite = false,
                )
            val approved = approveManual(web, mapper, manual)
            val writeStarted = CountDownLatch(1)
            val releaseWrite = CountDownLatch(1)
            target.afterCreate = {
                writeStarted.countDown()
                check(releaseWrite.await(60, TimeUnit.SECONDS))
            }
            val executor = Executors.newFixedThreadPool(2)
            val jobThread = CompletableFuture<Thread>()
            val manualThread = CompletableFuture<Thread>()
            try {
                val scheduledRun =
                    executor.submit {
                        jobThread.complete(Thread.currentThread())
                        job.job()
                    }
                assertTrue(writeStarted.await(30, TimeUnit.SECONDS))
                val pendingManual =
                    executor.submit<org.springframework.mock.web.MockHttpServletResponse> {
                        manualThread.complete(Thread.currentThread())
                        postSync(web, mapper, "/api/workout/copy-calendar-to-calendar", approved)
                    }
                awaitBlockedBy(manualThread.get(30, TimeUnit.SECONDS), jobThread.get(30, TimeUnit.SECONDS), "copyWorkoutsC2C")
                releaseWrite.countDown()
                scheduledRun.get(30, TimeUnit.SECONDS)
                assertEquals(409, pendingManual.get(30, TimeUnit.SECONDS).status)
                val saved =
                    mapper.readValue(
                        requireNotNull(store.result.get()),
                        org.freekode.tp2intervals.app.workout.schedule.ScheduledSyncResult::class.java,
                    )
                assertTrue(saved.failed)
                assertEquals(
                    org.freekode.tp2intervals.app.workout.schedule.ScheduledSyncFailureReason.COPY_ONCE_PENDING,
                    saved.failureReason,
                )
                assertEquals(1, saved.pendingCopyOnceOperations)
                val retry = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar/preview", manual)
                assertEquals(200, retry.status)
                val retryPreview = mapper.readValue(retry.contentAsString, CopyWorkoutsResponse::class.java)
                assertEquals(0, retryPreview.copied)
                assertTrue(retryPreview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_UNCERTAIN })
                val retried =
                    postSync(
                        web,
                        mapper,
                        "/api/workout/copy-calendar-to-calendar",
                        manual.copy(expectedActions = retryPreview.previewActions),
                    )
                assertEquals(200, retried.status)
                assertEquals(0, mapper.readValue(retried.contentAsString, CopyWorkoutsResponse::class.java).copied)
                assertEquals(1, target.createCount)
                assertEquals("PENDING", ledger.queryForObject("SELECT state FROM copy_once_records", String::class.java))
            } finally {
                releaseWrite.countDown()
                executor.shutdownNow()
                assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun `daily copy once preserves edits moves and deleted copies through HTTP`() {
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        for ((sourcePlatform, targetPlatform) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            val source = FakeRepository(sourcePlatform, "source")
            val target = FakeRepository(targetPlatform, "target")
            source.workouts.add(workout(sourcePlatform, "101", "Original").copy(date = today))
            val ledger = newLedger("daily-$sourcePlatform.sqlite")
            val copyOnce = CopyOnceService(listOf(source, target), ledger)
            val service = WorkoutService(listOf(source, target), emptyList(), copyOnce)
            val mapper = ObjectMapperFactory.objectMapper()
            val web = syncWeb(service, copyOnce, WorkoutScheduledJob(service, FakeScheduleStore().repository, mapper), mapper)
            val manual =
                request(sourcePlatform, targetPlatform).copy(
                    startDate = today,
                    endDate = today,
                    allowCopyOnceSourceWrite = false,
                )
            val first = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar", approveManual(web, mapper, manual))
            assertEquals(200, first.status)
            assertEquals(1, mapper.readValue(first.contentAsString, CopyWorkoutsResponse::class.java).copied)
            val existing = target.workouts.single()
            target.workouts[0] = existing.copy(details = existing.details.copy(name = "User edit"))
            val original = source.workouts.single()
            source.workouts[0] = original.copy(details = original.details.copy(name = "Updated source"))
            val repeated = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar", approveManual(web, mapper, manual))
            assertEquals(200, repeated.status)
            assertEquals(0, mapper.readValue(repeated.contentAsString, CopyWorkoutsResponse::class.java).copied)
            assertEquals(
                "User edit",
                target.workouts
                    .single()
                    .details.name,
            )
            target.workouts[0] = target.workouts.single().copy(date = today.plusDays(2))
            val moved = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar", approveManual(web, mapper, manual))
            assertEquals(200, moved.status)
            assertEquals(0, mapper.readValue(moved.contentAsString, CopyWorkoutsResponse::class.java).copied)
            assertEquals(today.plusDays(2), target.workouts.single().date)
            target.workouts.clear()
            val missing = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar/preview", manual)
            assertEquals(200, missing.status)
            val preview = mapper.readValue(missing.contentAsString, CopyWorkoutsResponse::class.java)
            assertTrue(preview.skippedWorkouts.any { it.reason == SkippedSyncReason.COPY_ONCE_MISSING })
            val executed =
                postSync(web, mapper, "/api/workout/copy-calendar-to-calendar", manual.copy(expectedActions = preview.previewActions))
            assertEquals(200, executed.status)
            assertEquals(0, mapper.readValue(executed.contentAsString, CopyWorkoutsResponse::class.java).copied)
            assertEquals(1, target.createCount)
        }
    }

    @Test
    fun `stale reconciliation previews return conflict without writing`() {
        for (mode in listOf(TrainerRoadSyncMode.ADD_MISSING, TrainerRoadSyncMode.MIRROR)) {
            val source = FakeRepository(Platform.INTERVALS, "source")
            val target = FakeRepository(Platform.TRAINING_PEAKS, "target")
            source.workouts.add(workout(Platform.INTERVALS, "101", "Original"))
            val copyOnce = CopyOnceService(listOf(source, target), newLedger("preview-conflict-$mode.sqlite"))
            val service = WorkoutService(listOf(source, target), emptyList(), copyOnce)
            val mapper = ObjectMapperFactory.objectMapper()
            val web = syncWeb(service, copyOnce, WorkoutScheduledJob(service, FakeScheduleStore().repository, mapper), mapper)
            val request =
                request(Platform.INTERVALS, Platform.TRAINING_PEAKS).copy(
                    trainerRoadSyncMode = mode,
                    allowStaleRemoval = mode == TrainerRoadSyncMode.MIRROR,
                )
            val approved = approveManual(web, mapper, request)
            val original = source.workouts.single()
            source.workouts[0] = original.copy(details = original.details.copy(name = "Changed"))

            val response = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar", approved)

            assertEquals(409, response.status)
            assertTrue(response.contentAsString.contains("preview again"))
            assertEquals(0, target.createCount)
            assertTrue(target.workouts.isEmpty())
        }
    }

    @Test
    fun `missing copy once preview is a conflict but other platform errors remain server errors`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "source")
        val target = FakeRepository(Platform.INTERVALS, "target")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val copyOnce = CopyOnceService(listOf(source, target), newLedger("preview-status.sqlite"))
        val service = WorkoutService(listOf(source, target), emptyList(), copyOnce)
        val mapper = ObjectMapperFactory.objectMapper()
        val web = syncWeb(service, copyOnce, WorkoutScheduledJob(service, FakeScheduleStore().repository, mapper), mapper)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS)

        val missing = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar", request)
        val invalid =
            postSync(
                web,
                mapper,
                "/api/workout/copy-calendar-to-calendar/preview",
                request.copy(startDate = date.plusDays(1)),
            )

        assertEquals(409, missing.status)
        assertTrue(missing.contentAsString.contains("preview again"))
        assertEquals(500, invalid.status)
        assertEquals(0, target.createCount)
    }

    private class FakeScheduleStore {
        val saved =
            java.util.concurrent.atomic
                .AtomicReference<ScheduleRequestEntity?>()
        val result =
            java.util.concurrent.atomic
                .AtomicReference<String?>()
        val claims =
            java.util.concurrent.atomic
                .AtomicInteger()
        val repository: ScheduleRequestRepository =
            Mockito.mock(ScheduleRequestRepository::class.java) { call ->
                when (call.method.name) {
                    "findAll" -> listOfNotNull(saved.get())
                    "findByRequestJson" -> null
                    "save" -> {
                        val entity = call.getArgument<ScheduleRequestEntity>(0)
                        ScheduleRequestEntity(1, entity.requestJson).also { saved.set(it) }
                    }
                    "claimDueAttempt" -> if (claims.incrementAndGet() == 1) 1 else 0
                    "updateLastResult" -> {
                        result.set(call.getArgument(1))
                        1
                    }
                    else -> Mockito.RETURNS_DEFAULTS.answer(call)
                }
            }
    }

    private fun syncWeb(
        service: WorkoutService,
        copyOnce: CopyOnceService,
        job: WorkoutScheduledJob,
        mapper: tools.jackson.databind.json.JsonMapper,
    ): org.springframework.test.web.servlet.MockMvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders
            .standaloneSetup(
                org.freekode.tp2intervals.rest.workout
                    .WorkoutController(service, copyOnce),
                org.freekode.tp2intervals.rest.workout
                    .WorkoutScheduledJobController(job),
            ).setControllerAdvice(
                org.freekode.tp2intervals.rest
                    .RestResponseEntityExceptionHandler(),
            ).setMessageConverters(
                org.springframework.http.converter.json
                    .JacksonJsonHttpMessageConverter(mapper),
            ).build()

    private fun postSync(
        web: org.springframework.test.web.servlet.MockMvc,
        mapper: tools.jackson.databind.json.JsonMapper,
        path: String,
        request: Any,
    ): org.springframework.mock.web.MockHttpServletResponse =
        web
            .perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .post(path)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(request)),
            ).andReturn()
            .response

    private fun approveManual(
        web: org.springframework.test.web.servlet.MockMvc,
        mapper: tools.jackson.databind.json.JsonMapper,
        request: CopyFromCalendarToCalendarRequest,
    ): CopyFromCalendarToCalendarRequest {
        val preview = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar/preview", request)
        assertEquals(200, preview.status, preview.contentAsString)
        return request.copy(expectedActions = mapper.readValue(preview.contentAsString, CopyWorkoutsResponse::class.java).previewActions)
    }

    private fun approveSchedule(
        web: org.springframework.test.web.servlet.MockMvc,
        mapper: tools.jackson.databind.json.JsonMapper,
        request: C2CTodayScheduledRequest,
    ) {
        val preview = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar/schedule/preview", request)
        assertEquals(200, preview.status)
        val token = mapper.readTree(preview.contentAsString).path("token").asString()
        val created = postSync(web, mapper, "/api/workout/copy-calendar-to-calendar/schedule", request.copy(copyOncePreviewToken = token))
        assertEquals(200, created.status)
    }

    private fun awaitBlockedBy(
        blocked: Thread,
        owner: Thread,
        method: String,
    ) {
        val threads = ManagementFactory.getThreadMXBean()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (true) {
            val info = threads.getThreadInfo(blocked.threadId(), 32)
            if (info != null &&
                info.threadState == Thread.State.BLOCKED &&
                info.lockOwnerId == owner.threadId() &&
                info.stackTrace.any { it.methodName == method }
            ) {
                return
            }
            if (!blocked.isAlive || System.nanoTime() >= deadline) {
                throw AssertionError("Expected $method to wait for the other sync; thread state: $info")
            }
            Thread.sleep(10)
        }
    }

    private fun newLedger(name: String): JdbcTemplate {
        val createTable =
            requireNotNull(
                jdbc.queryForObject(
                    "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'copy_once_records'",
                    String::class.java,
                ),
            )
        val fresh = JdbcTemplate(SQLiteDataSource().apply { url = "jdbc:sqlite:${temp.resolve(name)}" })
        fresh.execute(createTable)
        return fresh
    }
}
