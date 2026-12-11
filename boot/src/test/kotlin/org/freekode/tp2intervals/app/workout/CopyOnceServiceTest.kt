package org.freekode.tp2intervals.app.workout

import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.freekode.tp2intervals.domain.workout.CopyOnceMarker
import org.freekode.tp2intervals.domain.workout.CopyOnceCalendarNote
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.jdbc.core.JdbcTemplate
import org.sqlite.SQLiteDataSource
import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneId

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
              source_date TEXT, note_state TEXT, note_id TEXT, note_date TEXT, note_description TEXT,
              UNIQUE (source_platform, source_account, source_id, target_platform, target_account)
            )
        """.trimIndent())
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
        assertEquals(1, preview.adopted)
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals("Original", source.workouts.single().details.description)
        assertEquals(1, service.preview(request).alreadySynced)
        assertEquals(0, target.createCount)
    }

    @Test
    fun `a source marker conflicting with a local-only record remains uncertain`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original"))
        val service = CopyOnceService(listOf(source, target), jdbc)
        val request = request(Platform.TRAINING_PEAKS, Platform.INTERVALS).copy(allowCopyOnceSourceWrite = false)
        service.execute(request.copy(expectedActions = service.preview(request).previewActions))
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "999")
        source.workouts[0] = workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker")
        val preview = service.preview(request)
        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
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
        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
        assertEquals("PENDING", jdbc.queryForObject("SELECT state FROM copy_once_records", String::class.java))
        assertEquals("Original", source.workouts.single().details.description)
        assertEquals(1, target.createCount)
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
            assertEquals(listOf("201"), if (targetPlatform == Platform.INTERVALS)
                afterDeletion.skippedWorkouts.single().intervalsIds else afterDeletion.skippedWorkouts.single().trainingPeaksIds)
            service.execute(request.copy(expectedActions = afterDeletion.previewActions))
            assertEquals(1, target.createCount)
            jdbc.update("DELETE FROM copy_once_records")
            val afterDatabaseLoss = service.preview(request)
            assertEquals(0, afterDatabaseLoss.copied)
            assertEquals(SkippedSyncReason.COPY_ONCE_MISSING, afterDatabaseLoss.skippedWorkouts.single().reason)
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
        assertEquals(1, preview.adopted)
        assertEquals(SyncAction.ADOPT, preview.previewActions.single().action)
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals(0, target.createCount)
        assertEquals("201", CopyOnceMarker.parseDescription(source.workouts.single().details.description)!!.single().targetId)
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
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, service.preview(request).skippedWorkouts.single().reason)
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
    fun `known destination outside either window boundary is reported in both directions`() {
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
                assertEquals(SkippedSyncReason.COPY_ONCE_TARGET_OUTSIDE_WINDOW, result.skippedWorkouts.single().reason)
                assertEquals(outside, result.skippedWorkouts.single().outsideDate)
            }
        }
    }

    @Test
    fun `known source outside window is reported without modifying the target`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original").copy(date = date.minusDays(1)))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
        val preview = CopyOnceService(listOf(source, target), jdbc).preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_SOURCE_OUTSIDE_WINDOW, preview.skippedWorkouts.single().reason)
        assertEquals(date.minusDays(1), preview.skippedWorkouts.single().outsideDate)
    }

    @Test
    fun `failed ID lookup remains uncertain and never creates another copy`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu").apply { failLookup = true }
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker"))
        val preview = CopyOnceService(listOf(source, target), jdbc).preview(request(Platform.TRAINING_PEAKS, Platform.INTERVALS))
        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.COPY_ONCE_UNCERTAIN, preview.skippedWorkouts.single().reason)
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
        assertEquals(date, preview.previewActions.single().previousDate)
        assertEquals(date, preview.previewActions.single().targetDate)
        service.execute(request.copy(expectedActions = preview.previewActions))
        assertEquals(originalCopy, target.workouts.single())
        assertEquals(date.plusDays(1), target.notes.single().date)
        assertTrue(target.notes.single().description!!.contains("Existing Intervals.icu copy date: $date"))
        assertEquals(0, service.preview(request).moveNotes)
        source.workouts[0] = source.workouts.single().copy(date = date.plusDays(2))
        val next = service.preview(request)
        assertEquals(SyncAction.UPDATE_MOVE_NOTE, next.previewActions.single().action)
        service.execute(request.copy(expectedActions = next.previewActions))
        assertEquals(1, target.noteCreateCount)
        assertEquals(1, target.noteUpdateCount)
        assertEquals(date.plusDays(2), target.notes.single().date)
        assertEquals(originalCopy, target.workouts.single())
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
        assertEquals(SkippedSyncReason.COPY_ONCE_SOURCE_DATE_CHANGED, result.skippedWorkouts.single().reason)
        assertEquals(0, target.noteCreateCount)
    }

    @Test
    fun `existing link requires confirmed baseline before it can generate a note`() {
        val source = FakeRepository(Platform.TRAINING_PEAKS, "tp")
        val target = FakeRepository(Platform.INTERVALS, "icu")
        val marker = CopyOnceMarker(Platform.TRAINING_PEAKS, "101", Platform.INTERVALS, "icu", "201")
        source.workouts.add(workout(Platform.TRAINING_PEAKS, "101", "Original\n$marker").copy(date = date.plusDays(1)))
        target.workouts.add(targetWorkout(Platform.INTERVALS, "101", "201"))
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
    fun `default window uses the intervals athlete timezone`() {
        val icu = FakeRepository(Platform.INTERVALS, "icu")
        val window = CopyOnceService(listOf(icu), jdbc).defaultWindow()
        val today = LocalDate.now(ZoneId.of("Pacific/Honolulu"))
        assertEquals(today.minusDays(14), window.startDate)
        assertEquals(today.plusDays(14), window.endDate)
        assertEquals("Pacific/Honolulu", window.timezone)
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
        return Workout(WorkoutDetails(TrainingType.BIKE, "Destination", data.toSimpleString(), null, null, data), date, null)
    }

    private inner class FakeRepository(private val type: Platform, var account: String) : WorkoutRepository {
        val workouts = mutableListOf<Workout>()
        var createCount = 0
        var failAfterCreate = false
        var failMarker = false
        var failLookup = false
        var failNoteAfterCreate = false
        var noteCreateCount = 0
        var noteUpdateCount = 0
        val notes = mutableListOf<CopyOnceCalendarNote>()
        var createdDescription: String? = null
        var afterCreate: () -> Unit = {}
        override fun platform() = type
        override fun calendarAccountId() = account
        override fun calendarTimeZone(): ZoneId = ZoneId.of("Pacific/Honolulu")
        override fun getWorkoutLocation(id: String): LocalDate? {
            if (failLookup) throw PlatformException(type, "Lookup failed")
            return workouts.singleOrNull { it.details.externalData.idFor(type) == id }?.date
        }
        override fun getCopyOnceNote(id: String) = notes.singleOrNull { it.id == id }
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
        override fun getWorkoutsForReconciliation(startDate: LocalDate, endDate: LocalDate) =
            workouts.filter { workout -> workout.date?.let { it in startDate..endDate } == true }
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
            workouts.add(targetWorkout(type, requireNotNull(workout.details.externalData.idFor(sourcePlatform)), "201"))
            afterCreate()
            if (failAfterCreate) throw PlatformException(type, "Response lost")
            return "201"
        }
        override fun appendCopyOnceMarker(workout: Workout, marker: CopyOnceMarker) {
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
}
