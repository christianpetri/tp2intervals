package org.freekode.tp2intervals.app.workout

import config.mock.ObjectMapperFactory
import config.captureLogs
import org.freekode.tp2intervals.app.workout.schedule.C2CTodayScheduledRequest
import org.freekode.tp2intervals.domain.ExternalData
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.TrainingType
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.freekode.tp2intervals.domain.workout.Workout
import org.freekode.tp2intervals.domain.workout.WorkoutDetails
import org.freekode.tp2intervals.domain.workout.WorkoutRepository
import org.freekode.tp2intervals.domain.workout.TrainerRoadReconciliationSource
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.freekode.tp2intervals.infrastructure.TrainerRoadOccurrenceConflictException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class WorkoutServiceTest {
    private val date = LocalDate.of(2026, 11, 23)
    private val source = mock(WorkoutRepository::class.java)
    private val target = mock(WorkoutRepository::class.java)

    @Test
    fun `preview and successful sync log counts without workout details`() {
        val sourceWorkout = workout("987654321").let {
            it.copy(details = it.details.copy(name = "Private workout", description = "Private description"))
        }
        val existing = target(sourceWorkout, "123456789")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(sourceWorkout))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        val service = service()
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)

        val messages = captureLogs(WorkoutService::class.java) {
            service.previewTrainerRoadSync(request)
            service.copyWorkoutsC2C(request)
        }

        assertTrue(messages.any { it.contains("Calendar sync preview:") && it.contains("updated=1") })
        assertTrue(messages.any { it.contains("Calendar sync completed:") && it.contains("updated=1") })
        for (privateValue in listOf("Private workout", "Private description", "987654321", "123456789")) {
            assertFalse(messages.any { it.contains(privateValue) })
        }
    }

    @Test
    fun `failed sync does not log a successful result`() {
        val sourceWorkout = workout("1")
        val existing = target(sourceWorkout, "10")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(sourceWorkout))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        doThrow(IllegalStateException("write failed")).`when`(target).updateSyncedWorkout(sourceWorkout, existing)
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)

        val messages = captureLogs(WorkoutService::class.java) {
            assertThrows(IllegalStateException::class.java) { service().copyWorkoutsC2C(request) }
        }

        assertFalse(messages.any { it.contains("Calendar sync completed:") })
    }

    @Test
    fun `search and library copy logs omit names and external IDs`() {
        val sourceWorkout = workout("987654321")
        val container = LibraryContainer("Private library", date, false, 1, ExternalData.empty().withIntervals("123456789"))
        `when`(source.getWorkoutFromLibrary(sourceWorkout.details.externalData)).thenReturn(sourceWorkout)
        val service = service()
        val request = CopyFromLibraryToLibraryRequest(
            sourceWorkout.details.externalData, container, Platform.TRAINER_ROAD, Platform.INTERVALS,
        )

        val messages = captureLogs(WorkoutService::class.java) {
            service.findWorkoutsByName(Platform.TRAINER_ROAD, "Private search")
            service.copyWorkoutL2L(request)
        }

        assertTrue(messages.any { it.contains("workout search") })
        assertTrue(messages.any { it.contains("library-to-library copy") })
        for (privateValue in listOf("Private search", "Private library", "987654321", "123456789")) {
            assertFalse(messages.any { it.contains(privateValue) })
        }
    }

    private fun service(): WorkoutService {
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(target.platform()).thenReturn(Platform.INTERVALS)
        org.mockito.Mockito.doAnswer {
            TrainerRoadReconciliationSource(source.getWorkoutsForReconciliation(date, date), emptyList())
        }.`when`(source).getTrainerRoadReconciliationSource(date, date)
        return WorkoutService(listOf(source, target), emptyList())
    }

    @Test
    fun `copy once accepts ranges and rejects unsupported directions`() {
        val service = service()
        val once = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.COPY_ONCE)
        assertThrows(PlatformException::class.java) { service.validateCalendarRequest(once) }
        service.validateCalendarRequest(once.copy(
            sourcePlatform = Platform.TRAINING_PEAKS,
            targetPlatform = Platform.INTERVALS,
            endDate = date.plusDays(1),
        ))
        assertThrows(PlatformException::class.java) {
            service.validateCalendarRequest(once.copy(sourcePlatform = Platform.INTERVALS,
                targetPlatform = Platform.TRAINING_PEAKS, copyOnceMoveNotes = true))
        }
    }

    @Test
    fun `legacy removal is rejected before calendar access`() {
        assertThrows(PlatformException::class.java) { service().copyWorkoutsC2C(request().copy(removeStaleTrainerRoad = true)) }
        verify(source, never()).getWorkoutsForReconciliation(date, date)
        verify(target, never()).getWorkoutsForReconciliation(date, date)
    }

    @Test
    fun `old refresh requests cannot silently enable deletions`() {
        assertThrows(PlatformException::class.java) {
            service().copyWorkoutsC2C(request().copy(refreshSynced = true, removeStaleTrainerRoad = false))
        }
        verify(source, never()).getWorkoutsForReconciliation(date, date)
        verify(target, never()).getWorkoutsForReconciliation(date, date)
    }

    @Test
    fun `scheduled reconciliation option is passed to the daily request`() {
        val scheduled = C2CTodayScheduledRequest(
            listOf(TrainingType.BIKE), true, Platform.TRAINER_ROAD, Platform.INTERVALS, "18:00", removeStaleTrainerRoad = true,
        )
        assertEquals(true, scheduled.forToday().removeStaleTrainerRoad)
        val legacy = ObjectMapperFactory.objectMapper().readValue(
            """{"types":["BIKE"],"skipSynced":true,"sourcePlatform":"TRAINER_ROAD","targetPlatform":"INTERVALS"}""",
            C2CTodayScheduledRequest::class.java,
        )
        assertEquals(false, legacy.forToday().removeStaleTrainerRoad)
        assertEquals(false, legacy.mirrorByTrainerRoadId)
    }

    @Test
    fun `preview is read only and add missing mode never updates or deletes`() {
        val matched = workout("1")
        val new = workout("2")
        val existing = target(matched, "10")
        val stale = target(workout("3"), "30")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched, new))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing, stale))
        val request = request().copy(removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING)
        val service = service()

        val preview = service.previewTrainerRoadSync(request)
        assertEquals(1, preview.copied)
        assertEquals(1, preview.alreadySynced)
        assertEquals(listOf(MatchedSyncWorkout(date, "Workout 1", "1")), preview.matchedWorkouts)
        assertEquals(0, preview.updated)
        assertEquals(0, preview.removed)
        verify(target, never()).saveTrainerRoadWorkoutsToCalendar(listOf(new))

        val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        assertEquals(preview, result)
        verify(target).saveTrainerRoadWorkoutsToCalendar(listOf(new))
        verify(target, never()).updateSyncedWorkout(matched, existing)
        verify(target, never()).deleteSyncedWorkout(stale)
    }

    @Test
    fun `add missing executes only selected preview additions and rejects stale or invalid selections`() {
        val first = workout("1")
        val second = workout("2")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(first, second))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(emptyList())
        val service = service()
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING)
        val preview = service.previewTrainerRoadSync(request)
        val selected = preview.previewActions.single { it.trainerRoadId == "2" }

        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, selectedAddActions = emptyList()))
        }
        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, selectedAddActions = listOf(selected, selected)))
        }
        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, selectedAddActions = listOf(selected.copy(trainerRoadId = "3"))))
        }
        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(selectedAddActions = listOf(selected)))
        }
        val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, selectedAddActions = listOf(selected)))
        assertEquals(1, result.copied)
        assertEquals(listOf(selected), result.previewActions)
        verify(target).saveTrainerRoadWorkoutsToCalendar(listOf(second))

        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(first))
        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, selectedAddActions = listOf(selected)))
        }
    }

    @Test
    fun `mirror requires consent and skips unverified stale events`() {
        val matched = workout("1")
        val existing = target(matched, "10")
        val stale = target(workout("2"), "20")
        val request = request().copy(removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR)
        val service = service()
        assertThrows(PlatformException::class.java) { service.previewTrainerRoadSync(request) }
        assertThrows(PlatformException::class.java) { service.copyWorkoutsC2C(request) }
        verify(source, never()).getWorkoutsForReconciliation(date, date)

        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing, stale))
        val result = service.copyWorkoutsC2C(request.copy(allowStaleRemoval = true))
        assertEquals(1, result.updated)
        assertEquals(0, result.removed)
        assertEquals(1, result.skipped)
        assertTrue(result.matchedWorkouts.isEmpty())
        val order = inOrder(target)
        order.verify(target).saveTrainerRoadWorkoutsToCalendar(emptyList())
        order.verify(target).updateSyncedWorkout(matched, existing)
        verify(target, never()).deleteSyncedWorkout(stale)
    }

    @Test
    fun `mirror leaves unchanged workouts alone and counts them as already synced`() {
        val matched = workout("1")
        val existing = target(matched, "10")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        `when`(target.isTrainerRoadWorkoutUpToDate(matched, existing)).thenReturn(true)
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)
        val service = service()

        val preview = service.previewTrainerRoadSync(request)
        assertEquals(1, preview.alreadySynced)
        assertEquals(listOf(MatchedSyncWorkout(date, "Workout 1", "1")), preview.matchedWorkouts)
        assertEquals(0, preview.updated)
        assertTrue(preview.previewActions.isEmpty())
        val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        assertEquals(preview, result)
        verify(target, never()).updateSyncedWorkout(matched, existing)
        verify(target, never()).deleteSyncedWorkout(existing)
    }

    @Test
    fun `TrainingPeaks mirror previews and confirms destination IDs`() {
        val matched = workout("1")
        val stale = workout("2")
        val existing = matched.copy(details = matched.details.copy(
            externalData = matched.details.externalData.withTrainingPeaks("10"),
        ))
        val staleTarget = stale.copy(details = stale.details.copy(
            externalData = stale.details.externalData.withTrainingPeaks("20"),
        ))
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(target.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(source.getTrainerRoadReconciliationSource(date, date))
            .thenReturn(TrainerRoadReconciliationSource(listOf(matched), emptyList()))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing, staleTarget))
        `when`(target.hasExplicitTrainerRoadId(existing)).thenReturn(true)
        `when`(target.hasExplicitTrainerRoadId(staleTarget)).thenReturn(true)
        val service = WorkoutService(listOf(source, target), emptyList())
        val request = request().copy(targetPlatform = Platform.TRAINING_PEAKS,
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)

        val preview = service.previewTrainerRoadSync(request)

        assertEquals(listOf("10", "20"), preview.previewActions.map { it.trainingPeaksId })
        assertTrue(preview.previewActions.all { it.intervalsId == null })
        service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = emptyList()))
        verify(target).updateSyncedWorkout(matched, existing)
        verify(target).deleteSyncedWorkout(staleTarget)
    }

    @Test
    fun `TrainingPeaks mirror stops if a destination identity changes after preview`() {
        val sourceWorkout = workout("1")
        val first = sourceWorkout.copy(details = sourceWorkout.details.copy(
            externalData = sourceWorkout.details.externalData.withTrainingPeaks("10"),
        ))
        val replacement = first.copy(details = first.details.copy(
            externalData = first.details.externalData.withTrainingPeaks("11"),
        ))
        `when`(source.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(target.platform()).thenReturn(Platform.TRAINING_PEAKS)
        org.mockito.Mockito.doReturn(TrainerRoadReconciliationSource(listOf(sourceWorkout), emptyList()))
            .`when`(source).getTrainerRoadReconciliationSource(date, date)
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(first), listOf(replacement))
        `when`(target.hasExplicitTrainerRoadId(first)).thenReturn(true)
        `when`(target.hasExplicitTrainerRoadId(replacement)).thenReturn(true)
        val service = WorkoutService(listOf(source, target), emptyList())
        val request = request().copy(targetPlatform = Platform.TRAINING_PEAKS,
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)
        val preview = service.previewTrainerRoadSync(request)

        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions,
                expectedUnidentifiedActivityDates = emptyList()))
        }
        verify(target, never()).saveTrainerRoadWorkoutsToCalendar(org.mockito.ArgumentMatchers.anyList())
        verify(target, never()).updateSyncedWorkout(sourceWorkout, replacement)
    }

    @Test
    fun `mirror aborts if an unchanged workout changes after preview`() {
        val matched = workout("1")
        val existing = target(matched, "10")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        `when`(target.isTrainerRoadWorkoutUpToDate(matched, existing)).thenReturn(true, false)
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)
        val service = service()
        val preview = service.previewTrainerRoadSync(request)

        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        }
        verify(target, never()).updateSyncedWorkout(matched, existing)
    }

    @Test
    fun `mirror copies a moved workout and removes its old event only after the copy succeeds`() {
        val moved = workout("1")
        val old = target(moved.copy(date = date.plusDays(1)), "10")
        val service = service()
        `when`(source.getTrainerRoadReconciliationSource(date, date.plusDays(1)))
            .thenReturn(TrainerRoadReconciliationSource(listOf(moved), emptyList()))
        `when`(target.getWorkoutsForReconciliation(date, date.plusDays(1))).thenReturn(listOf(old))
        val request = request().copy(endDate = date.plusDays(1), trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)
        doThrow(IllegalStateException("copy failed")).`when`(target).saveTrainerRoadWorkoutsToCalendar(listOf(moved))

        assertThrows(IllegalStateException::class.java) { service.copyWorkoutsC2C(request) }
        verify(target, never()).deleteSyncedWorkout(old)
    }

    @Test
    fun `new mode skips ambiguous source and target IDs`() {
        val duplicated = workout("1")
        val matched = workout("2")
        val first = target(matched, "20")
        val second = target(matched, "21")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(duplicated, duplicated, matched))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(first, second))
        val request = request().copy(removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING)

        val result = service().copyWorkoutsC2C(request)

        assertEquals(3, result.skipped)
        assertEquals(0, result.copied)
        assertEquals(0, result.updated)
        assertEquals(
            listOf(SkippedSyncReason.DUPLICATE_TRAINERROAD_ID, SkippedSyncReason.DUPLICATE_TRAINERROAD_ID, SkippedSyncReason.DUPLICATE_INTERVALS_ID),
            result.skippedWorkouts.map { it.reason },
        )
        assertEquals(listOf("20", "21"), result.skippedWorkouts.last().intervalsIds)
    }

    @Test
    fun `unidentified activities and unverified stale workouts are reported`() {
        val nextDay = date.plusDays(1)
        val new = workout("1")
        val staleOnSameDay = target(workout("2"), "20")
        val staleOnOtherDay = target(workout("3").copy(date = nextDay), "30")
        val protected = target(workout("4"), "40", clearId = false)
        val service = service()
        `when`(source.getTrainerRoadReconciliationSource(date, nextDay))
            .thenReturn(TrainerRoadReconciliationSource(listOf(new), listOf(date)))
        `when`(target.getWorkoutsForReconciliation(date, nextDay))
            .thenReturn(listOf(staleOnSameDay, staleOnOtherDay, protected))
        val request = request().copy(
            endDate = nextDay, removeStaleTrainerRoad = false,
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )

        val preview = service.previewTrainerRoadSync(request)
        assertEquals(listOf(date), preview.unidentifiedActivityDates)
        assertEquals(1, preview.copied)
        assertEquals(0, preview.removed)
        assertEquals(3, preview.skipped)
        assertEquals(2, preview.skippedWorkouts.count { it.reason == SkippedSyncReason.UNVERIFIED_SOURCE_DELETION })
        assertEquals(1, preview.skippedWorkouts.count { it.reason == SkippedSyncReason.PROTECTED_EVENT })

        val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        assertEquals(preview, result)
        verify(target).saveTrainerRoadWorkoutsToCalendar(listOf(new))
        verify(target, never()).deleteSyncedWorkout(staleOnSameDay)
        verify(target, never()).deleteSyncedWorkout(staleOnOtherDay)
        verify(target, never()).deleteSyncedWorkout(protected)
    }

    @Test
    fun `mirror aborts when an unidentified activity appears after preview`() {
        val stale = target(workout("2"), "20")
        val service = service()
        org.mockito.Mockito.doReturn(
            TrainerRoadReconciliationSource(emptyList(), emptyList()),
            TrainerRoadReconciliationSource(emptyList(), listOf(date)),
        ).`when`(source).getTrainerRoadReconciliationSource(date, date)
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(stale))
        val request = request().copy(
            removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )
        val preview = service.previewTrainerRoadSync(request)

        assertEquals(0, preview.removed)
        assertEquals(1, preview.skipped)
        assertThrows(SyncPreviewConflictException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        }
        verify(target, never()).deleteSyncedWorkout(stale)
        verify(target, never()).saveTrainerRoadWorkoutsToCalendar(emptyList())
    }

    @Test
    fun `mirror rejects a preview confirmation without unidentified activity dates`() {
        val stale = target(workout("2"), "20")
        val service = service()
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(emptyList())
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(stale))
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)
        val preview = service.previewTrainerRoadSync(request)

        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))
        }
        verify(target, never()).deleteSyncedWorkout(stale)
    }

    @Test
    fun `mirror rejects invalid source IDs before reading or changing the target`() {
        val service = service()
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(workout("0")))
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)

        assertThrows(PlatformException::class.java) { service.copyWorkoutsC2C(request) }
        verify(target, never()).getWorkoutsForReconciliation(date, date)
        verify(target, never()).saveTrainerRoadWorkoutsToCalendar(emptyList())
    }

    @Test
    fun `mirror protects an old marked event despite unidentified activities`() {
        val moved = workout("1")
        val old = target(moved.copy(date = date.plusDays(1)), "10")
        val service = service()
        `when`(source.getTrainerRoadReconciliationSource(date, date.plusDays(2)))
            .thenReturn(TrainerRoadReconciliationSource(listOf(moved), listOf(date.plusDays(2))))
        `when`(target.getWorkoutsForReconciliation(date, date.plusDays(2))).thenReturn(listOf(old))
        val request = request().copy(
            endDate = date.plusDays(2), trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )

        val preview = service.previewTrainerRoadSync(request)

        assertEquals(1, preview.copied)
        assertEquals(0, preview.removed)
        assertEquals(1, preview.skipped)
        assertEquals(listOf(date.plusDays(2)), preview.unidentifiedActivityDates)
        service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        verify(target).saveTrainerRoadWorkoutsToCalendar(listOf(moved))
        verify(target, never()).deleteSyncedWorkout(old)
    }

    @Test
    fun `add missing reports unidentified activities without blocking identifiable workouts`() {
        val new = workout("1")
        val service = service()
        org.mockito.Mockito.doReturn(TrainerRoadReconciliationSource(listOf(new), listOf(date)))
            .`when`(source).getTrainerRoadReconciliationSource(date, date)
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(emptyList())
        val request = request().copy(removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING)

        val preview = service.previewTrainerRoadSync(request)
        assertEquals(1, preview.copied)
        assertEquals(listOf(date), preview.unidentifiedActivityDates)
        val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        assertEquals(preview, result)
        verify(target).saveTrainerRoadWorkoutsToCalendar(listOf(new))
    }

    @Test
    fun `unidentified activity outside requested range does not hide unverified removal`() {
        val stale = target(workout("2"), "20")
        val service = service()
        org.mockito.Mockito.doReturn(TrainerRoadReconciliationSource(emptyList(), listOf(date.plusDays(1))))
            .`when`(source).getTrainerRoadReconciliationSource(date, date)
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(stale))
        val request = request().copy(
            removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )

        val preview = service.previewTrainerRoadSync(request)
        assertEquals(0, preview.removed)
        assertTrue(preview.unidentifiedActivityDates.isEmpty())
        assertEquals(1, preview.skipped)
        service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        verify(target, never()).deleteSyncedWorkout(stale)
    }

    @Test
    fun `failed update prevents stale deletions`() {
        val matched = workout("1")
        val existing = target(matched, "10")
        val stale = target(workout("2"), "20")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing, stale))
        doThrow(IllegalStateException("update failed")).`when`(target).updateSyncedWorkout(matched, existing)
        val request = request().copy(
            removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )

        assertThrows(IllegalStateException::class.java) { service().copyWorkoutsC2C(request) }
        verify(target, never()).deleteSyncedWorkout(stale)
    }

    @Test
    fun `scheduled mode runs only for today with consent preserved`() {
        val scheduled = C2CTodayScheduledRequest(
            listOf(TrainingType.BIKE), true, Platform.TRAINER_ROAD, Platform.INTERVALS,
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true, mirrorByTrainerRoadId = true,
        )
        val request = scheduled.forToday()
        assertEquals(LocalDate.now(), request.startDate)
        assertEquals(request.startDate, request.endDate)
        assertEquals(TrainerRoadSyncMode.MIRROR, request.trainerRoadSyncMode)
        assertEquals(true, request.allowStaleRemoval)
        assertEquals(true, scheduled.mirrorByTrainerRoadId)
    }

    @Test
    fun `changed plan after preview aborts before any writes`() {
        val matched = workout("1")
        val existing = target(matched, "10")
        val stale = target(workout("2"), "20")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched))
        `when`(target.getWorkoutsForReconciliation(date, date))
            .thenReturn(listOf(existing, stale), emptyList())
        val request = request().copy(
            removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )
        val service = service()
        val preview = service.previewTrainerRoadSync(request)
        assertEquals(listOf(SyncAction.UPDATE), preview.previewActions.map { it.action })

        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates))
        }
        verify(target, never()).saveTrainerRoadWorkoutsToCalendar(emptyList())
        verify(target, never()).updateSyncedWorkout(matched, existing)
        verify(target, never()).deleteSyncedWorkout(stale)
    }

    @Test
    fun `preview actions without an Intervals ID deserialize for confirmation`() {
        val request = ObjectMapperFactory.objectMapper().readValue(
            """{"startDate":"2026-11-23","endDate":"2026-11-23","types":["BIKE"],"skipSynced":true,"sourcePlatform":"TRAINER_ROAD","targetPlatform":"INTERVALS","trainerRoadSyncMode":"ADD_MISSING","expectedActions":[{"action":"ADD","date":"2026-11-23","name":"Workout","trainerRoadId":"123"}]}""",
            CopyFromCalendarToCalendarRequest::class.java,
        )
        val action = requireNotNull(request.expectedActions).single()
        assertEquals(SyncAction.ADD, action.action)
        assertEquals(null, action.intervalsId)
    }

    @Test
    fun `new modes leave events without TrainerRoad identity untouched`() {
        val sourceWorkout = workout("1")
        val unrelated = sourceWorkout.copy(details = sourceWorkout.details.copy(externalData = ExternalData.empty().withIntervals("10")))
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(sourceWorkout))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(unrelated))
        val request = request().copy(
            removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )

        val result = service().copyWorkoutsC2C(request)

        assertEquals(1, result.copied)
        assertEquals(0, result.updated)
        assertEquals(0, result.removed)
        verify(target, never()).updateSyncedWorkout(sourceWorkout, unrelated)
        verify(target, never()).deleteSyncedWorkout(unrelated)
    }

    @Test
    fun `mirror protects events without a clear TrainerRoad ID`() {
        val matched = workout("1")
        val untrackedMatch = target(matched, "10", clearId = false).copy(
            details = matched.details.copy(
                description = org.freekode.tp2intervals.infrastructure.Signature.description,
                externalData = matched.details.externalData.withIntervals("10"),
            ),
        )
        val untrackedStale = target(workout("2"), "20", clearId = false)
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(untrackedMatch, untrackedStale))
        val request = request().copy(
            removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )

        val result = service().copyWorkoutsC2C(request)

        assertEquals(0, result.copied)
        assertEquals(0, result.updated)
        assertEquals(0, result.removed)
        assertEquals(2, result.skipped)
        assertTrue(result.skippedWorkouts.all { it.reason == SkippedSyncReason.PROTECTED_EVENT })
        verify(target, never()).updateSyncedWorkout(matched, untrackedMatch)
        verify(target, never()).deleteSyncedWorkout(untrackedStale)
    }

    @Test
    fun `mirror updates clear matches but skips stale and ambiguous matches`() {
        val matched = workout("1")
        val duplicate = workout("2")
        val existing = target(matched, "10")
        val first = target(duplicate, "20")
        val second = target(duplicate, "21")
        val stale = target(workout("3"), "30")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched, duplicate))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing, first, second, stale))
        val request = request().copy(
            removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
            allowStaleRemoval = true,
        )
        val service = service()
        val preview = service.previewTrainerRoadSync(request)
        assertEquals(1, preview.updated)
        assertEquals(0, preview.removed)
        assertEquals(2, preview.skipped)

        assertEquals(preview, service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates)))
        verify(target).updateSyncedWorkout(matched, existing)
        verify(target, never()).deleteSyncedWorkout(stale)
        verify(target, never()).updateSyncedWorkout(duplicate, first)
        verify(target, never()).deleteSyncedWorkout(second)
    }

    @Test
    fun `add missing skips an untracked matching event without duplicating it`() {
        val matched = workout("1")
        val untracked = target(matched, "10")
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(untracked))
        val result = service().copyWorkoutsC2C(request().copy(
            removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING,
        ))

        assertEquals(0, result.copied)
        assertEquals(1, result.alreadySynced)
        verify(target, never()).updateSyncedWorkout(matched, untracked)
        verify(target, never()).deleteSyncedWorkout(untracked)
    }

    @Test
    fun `overlapping syncs recheck the calendar after the first finishes`() {
        val sourceWorkout = workout("1")
        val existing = AtomicReference<Workout?>(null)
        val firstSave = CountDownLatch(1)
        val releaseSave = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val secondRead = CountDownLatch(1)
        val reads = AtomicInteger()
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(sourceWorkout))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenAnswer {
            if (reads.incrementAndGet() == 2) secondRead.countDown()
            listOfNotNull(existing.get())
        }
        org.mockito.Mockito.doAnswer { invocation ->
            val toSave = invocation.getArgument<List<Workout>>(0)
            if (toSave.isNotEmpty()) {
                firstSave.countDown()
                check(releaseSave.await(5, TimeUnit.SECONDS))
                existing.set(sourceWorkout.copy(details = sourceWorkout.details.copy(
                    externalData = sourceWorkout.details.externalData.withIntervals("10"),
                )))
            }
            null
        }.`when`(target).saveTrainerRoadWorkoutsToCalendar(org.mockito.ArgumentMatchers.anyList())
        val service = service()
        val request = request().copy(removeStaleTrainerRoad = false, trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit<CopyWorkoutsResponse> { service.copyWorkoutsC2C(request) }
            assertTrue(firstSave.await(5, TimeUnit.SECONDS))
            val second = executor.submit<CopyWorkoutsResponse> {
                secondStarted.countDown()
                service.copyWorkoutsC2C(request)
            }
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS))
            assertFalse(secondRead.await(300, TimeUnit.MILLISECONDS))
            releaseSave.countDown()

            assertEquals(1, first.get(5, TimeUnit.SECONDS).copied)
            val result = second.get(5, TimeUnit.SECONDS)
            assertEquals(0, result.copied)
            assertEquals(1, result.alreadySynced)
        } finally {
            releaseSave.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `legacy skip synced uses event identity`() {
        val sourceWorkout = workout("1")
        val tracked = target(sourceWorkout, "10", "Renamed")
        `when`(source.getWorkoutsFromCalendar(date, date)).thenReturn(listOf(sourceWorkout))
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(sourceWorkout))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(tracked))

        val result = service().copyWorkoutsC2C(request().copy(removeStaleTrainerRoad = false))

        assertEquals(0, result.copied)
        assertEquals(1, result.alreadySynced)
    }

    @Test
    fun `TrainerRoad time takes priority over fallback for new workouts in both sync paths`() {
        val timed = workout("1").withStartTime(LocalTime.of(7, 30))
        val untimed = workout("2")
        val savedTimes = mutableListOf<List<LocalTime?>>()
        `when`(source.getWorkoutsFromCalendar(date, date)).thenReturn(listOf(timed, untimed))
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(timed, untimed))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(emptyList())
        org.mockito.Mockito.doAnswer { invocation ->
            savedTimes.add(invocation.getArgument<List<Workout>>(0).map { it.startTime })
            null
        }.`when`(target).saveTrainerRoadWorkoutsToCalendar(org.mockito.ArgumentMatchers.anyList())
        val service = service()

        service.copyWorkoutsC2C(request().copy(skipSynced = false, defaultStartTime = "18:00"))
        service.copyWorkoutsC2C(request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING, defaultStartTime = "18:00"))
        service.copyWorkoutsC2C(request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING))

        assertEquals(listOf(
            listOf(LocalTime.of(7, 30), LocalTime.of(18, 0)),
            listOf(LocalTime.of(7, 30), LocalTime.of(18, 0)),
            listOf(LocalTime.of(7, 30), null),
        ), savedTimes)
    }

    @Test
    fun `mirror compares and updates with TrainerRoad time instead of default`() {
        val timed = workout("1").withStartTime(LocalTime.of(7, 30))
        val existing = target(timed, "10")
        val compared = mutableListOf<LocalTime?>()
        val updated = mutableListOf<LocalTime?>()
        `when`(source.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(timed))
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        org.mockito.Mockito.doAnswer { invocation ->
            compared.add(invocation.getArgument<Workout>(0).startTime)
            false
        }.`when`(target).isTrainerRoadWorkoutUpToDate(timed, existing)
        org.mockito.Mockito.doAnswer { invocation ->
            updated.add(invocation.getArgument<Workout>(0).startTime)
            null
        }.`when`(target).updateSyncedWorkout(timed, existing)

        service().copyWorkoutsC2C(request().copy(
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true, defaultStartTime = "18:00",
        ))

        assertEquals(listOf(LocalTime.of(7, 30)), compared)
        assertEquals(compared, updated)
    }

    @Test
    fun `mirror reconciles both Intervals and TrainingPeaks directions using source identity`() {
        val today = LocalDate.now()
        val pairs = listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )

        pairs.forEach { (sourcePlatform, targetPlatform) ->
            val sourceRepository = mock(WorkoutRepository::class.java)
            val targetRepository = mock(WorkoutRepository::class.java)
            `when`(sourceRepository.platform()).thenReturn(sourcePlatform)
            `when`(targetRepository.platform()).thenReturn(targetPlatform)
            val sourceData = if (sourcePlatform == Platform.TRAINING_PEAKS) {
                ExternalData.empty().withTrainingPeaks("source-id")
            } else {
                ExternalData.empty().withIntervals("source-id")
            }
            val sourceWorkout = Workout(
                WorkoutDetails(TrainingType.BIKE, "Updated source", null, null, null, sourceData),
                today,
                null,
            )
            val existingData = if (sourcePlatform == Platform.TRAINING_PEAKS) {
                ExternalData.empty().withIntervals("target-event").withTrainingPeaks("source-id")
            } else {
                ExternalData.empty().withTrainingPeaks("target-event").withIntervals("source-id")
            }
            val existing = sourceWorkout.copy(
                details = sourceWorkout.details.copy(externalData = existingData, name = "Old target",
                    description = existingData.toSimpleString()),
            )
            val staleData = if (sourcePlatform == Platform.TRAINING_PEAKS) {
                ExternalData.empty().withIntervals("stale-event").withTrainingPeaks("stale-id")
            } else {
                ExternalData.empty().withTrainingPeaks("stale-event").withIntervals("stale-id")
            }
            val stale = sourceWorkout.copy(details = sourceWorkout.details.copy(externalData = staleData, name = "Stale",
                description = staleData.toSimpleString()))
            if (sourcePlatform == Platform.INTERVALS) {
                `when`(sourceRepository.getWorkoutsForReconciliationSource(today, today, listOf(TrainingType.BIKE))).thenReturn(listOf(sourceWorkout))
            } else {
                `when`(sourceRepository.getWorkoutsForReconciliation(today, today)).thenReturn(listOf(sourceWorkout))
            }
            `when`(targetRepository.getWorkoutsForReconciliation(today, today)).thenReturn(listOf(existing, stale))
            `when`(targetRepository.hasExplicitSyncId(existing, sourcePlatform)).thenReturn(true)
            `when`(targetRepository.hasExplicitSyncId(stale, sourcePlatform)).thenReturn(true)
            `when`(targetRepository.isSyncedWorkoutUpToDate(sourceWorkout, existing, sourcePlatform)).thenReturn(false)

            val service = WorkoutService(listOf(sourceRepository, targetRepository), emptyList())
            val request = CopyFromCalendarToCalendarRequest(
                today, today, listOf(TrainingType.BIKE), true, sourcePlatform, targetPlatform,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
            )
            val preview = service.previewTrainerRoadSync(request)

            assertEquals(1, preview.updated)
            assertEquals(if (targetPlatform == Platform.INTERVALS) 0 else 1, preview.removed)
            assertEquals(if (targetPlatform == Platform.INTERVALS) listOf("source-id") else listOf("source-id", "stale-id"),
                preview.previewActions.map { it.sourceId })
            assertTrue(preview.previewActions.all { it.sourcePlatform == sourcePlatform })
            val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))
            assertEquals(preview, result)
            verify(targetRepository).saveSyncedWorkouts(sourcePlatform, emptyList())
            verify(targetRepository).updateSyncedWorkout(sourceWorkout, existing, sourcePlatform)
            if (targetPlatform == Platform.INTERVALS) verify(targetRepository, never()).deleteSyncedWorkout(stale, sourcePlatform)
            else verify(targetRepository).deleteSyncedWorkout(stale, sourcePlatform)
        }
    }

    @Test
    fun `Intervals and TrainingPeaks sync allows past and future ranges`() {
        val sourceRepository = mock(WorkoutRepository::class.java)
        val targetRepository = mock(WorkoutRepository::class.java)
        `when`(sourceRepository.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(targetRepository.platform()).thenReturn(Platform.INTERVALS)
        val service = WorkoutService(listOf(sourceRepository, targetRepository), emptyList())
        val today = LocalDate.now()
        for ((from, to) in listOf(
            Platform.TRAINING_PEAKS to Platform.INTERVALS,
            Platform.INTERVALS to Platform.TRAINING_PEAKS,
        )) {
            for (mode in listOf(TrainerRoadSyncMode.ADD_MISSING, TrainerRoadSyncMode.MIRROR)) {
                val request = CopyFromCalendarToCalendarRequest(
                    today.plusDays(2), today.plusDays(28), listOf(TrainingType.BIKE), true, from, to,
                    trainerRoadSyncMode = mode, allowStaleRemoval = mode == TrainerRoadSyncMode.MIRROR,
                )
                service.validateCalendarRequest(request)
                service.validateCalendarRequest(request.copy(startDate = today.minusDays(7), endDate = today.minusDays(1)))
                assertThrows(PlatformException::class.java) {
                    service.validateCalendarRequest(request.copy(startDate = today, endDate = today.minusDays(1)))
                }
            }
        }
    }

    @Test
    fun `Intervals is read as resolved source calendar data during reconciliation`() {
        val sourceRepository = mock(WorkoutRepository::class.java)
        val targetRepository = mock(WorkoutRepository::class.java)
        `when`(sourceRepository.platform()).thenReturn(Platform.INTERVALS)
        `when`(targetRepository.platform()).thenReturn(Platform.TRAINING_PEAKS)
        val sourceWorkout = Workout(
            WorkoutDetails(TrainingType.BIKE, "Source", null, null, null, ExternalData.empty().withIntervals("source-id")),
            date,
            null,
        )
        `when`(sourceRepository.getWorkoutsForReconciliationSource(date, date, listOf(TrainingType.BIKE))).thenReturn(listOf(sourceWorkout))
        `when`(targetRepository.getWorkoutsForReconciliation(date, date)).thenReturn(emptyList())
        val request = CopyFromCalendarToCalendarRequest(
            date, date, listOf(TrainingType.BIKE), true,
            Platform.INTERVALS, Platform.TRAINING_PEAKS,
            trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING, allowStaleRemoval = false,
        )

        val preview = WorkoutService(listOf(sourceRepository, targetRepository), emptyList()).previewTrainerRoadSync(request)

        assertEquals(1, preview.copied)
        verify(sourceRepository).getWorkoutsForReconciliationSource(date, date, listOf(TrainingType.BIKE))
        verify(sourceRepository, never()).getWorkoutsForReconciliation(date, date)
    }

    @Test
    fun `mirror previews and updates yesterday's matching TrainerRoad workout`() {
        val yesterday = LocalDate.now().minusDays(1)
        val sourceWorkout = workout("123").copy(date = yesterday)
        val existing = target(sourceWorkout, "10")
        val service = service()
        `when`(source.getTrainerRoadReconciliationSource(yesterday, yesterday))
            .thenReturn(TrainerRoadReconciliationSource(listOf(sourceWorkout), emptyList()))
        `when`(target.getWorkoutsForReconciliation(yesterday, yesterday)).thenReturn(listOf(existing))
        `when`(target.hasExplicitTrainerRoadId(existing)).thenReturn(true)
        val request = request().copy(
            startDate = yesterday, endDate = yesterday, removeStaleTrainerRoad = false,
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )

        val preview = service.previewTrainerRoadSync(request)
        assertEquals(1, preview.updated)
        assertEquals(0, preview.copied)
        assertEquals(0, preview.removed)
        service.copyWorkoutsC2C(request.copy(
            expectedActions = preview.previewActions,
            expectedUnidentifiedActivityDates = preview.unidentifiedActivityDates,
        ))
        verify(target).updateSyncedWorkout(sourceWorkout, existing)
        verify(target, never()).deleteSyncedWorkout(existing)
    }

    @Test
    fun `mirror does not copy protected source workouts`() {
        val today = LocalDate.now()
        val sourceRepository = mock(WorkoutRepository::class.java)
        val targetRepository = mock(WorkoutRepository::class.java)
        `when`(sourceRepository.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(targetRepository.platform()).thenReturn(Platform.INTERVALS)
        val protectedSource = Workout(
            WorkoutDetails(
                TrainingType.BIKE, "Completed source", null, null, null,
                ExternalData.empty().withTrainingPeaks("tp-1"),
            ),
            today,
            null,
            protectedFromTrainerRoadSync = true,
        )
        `when`(sourceRepository.getWorkoutsForReconciliation(today, today)).thenReturn(listOf(protectedSource))
        `when`(targetRepository.getWorkoutsForReconciliation(today, today)).thenReturn(emptyList())
        val request = CopyFromCalendarToCalendarRequest(
            today, today, listOf(TrainingType.BIKE), true,
            Platform.TRAINING_PEAKS, Platform.INTERVALS,
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true,
        )

        val preview = WorkoutService(listOf(sourceRepository, targetRepository), emptyList()).previewTrainerRoadSync(request)

        assertEquals(0, preview.copied)
        assertEquals(SkippedSyncReason.PROTECTED_EVENT, preview.skippedWorkouts.single().reason)
    }

    @Test
    fun `mirror matches a moved TrainerRoad occurrence outside the selected dates`() {
        val sourceWorkout = workout("123").let {
            it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity("event-1")))
        }
        val existing = target(sourceWorkout.copy(date = date.minusDays(1)), "42")
            .copy(intervalsExternalId = "tp2i:v1:tr:event-1")
        val service = service()
        org.mockito.Mockito.doReturn(TrainerRoadReconciliationSource(listOf(sourceWorkout), emptyList()))
            .`when`(source).getTrainerRoadReconciliationSource(date, date)
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(emptyList())
        `when`(target.getOtherWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        `when`(target.hasExplicitTrainerRoadId(existing)).thenReturn(true)
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)

        val preview = service.previewTrainerRoadSync(request)
        assertEquals(1, preview.updated)
        assertEquals(0, preview.copied)
        assertEquals(date.minusDays(1), preview.previewActions.single().previousDate)
        service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = emptyList()))
        verify(target).updateSyncedWorkout(sourceWorkout, existing)
    }

    @Test
    fun `mirror protects an event whose source occurrence exists outside the selected dates`() {
        val existingSource = workout("123").let {
            it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity("event-1")))
        }
        val existing = target(existingSource, "42").copy(intervalsExternalId = "tp2i:v1:tr:event-1")
        val service = service()
        org.mockito.Mockito.doReturn(TrainerRoadReconciliationSource(emptyList(), emptyList()))
            .`when`(source).getTrainerRoadReconciliationSource(date, date)
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        val preview = service.previewTrainerRoadSync(request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true))
        assertEquals(0, preview.removed)
        assertEquals(SkippedSyncReason.UNVERIFIED_SOURCE_DELETION, preview.skippedWorkouts.single().reason)
    }

    @Test
    fun `does not attach two occurrences to one legacy event`() {
        fun occurrence(id: String) = workout("123").let {
            it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity(id)))
        }
        val first = occurrence("event-1")
        val second = occurrence("event-2")
        val legacy = target(workout("123"), "42")
        val service = service()
        org.mockito.Mockito.doReturn(TrainerRoadReconciliationSource(listOf(first, second), emptyList()))
            .`when`(source).getTrainerRoadReconciliationSource(date, date)
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(legacy))
        val result = service.previewTrainerRoadSync(request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true))
        assertEquals(0, result.updated)
        assertEquals(0, result.copied)
        assertEquals(2, result.skipped)
    }

    @Test
    fun `protects a conflicting note identity outside the selected range`() {
        val sourceRepository = mock(WorkoutRepository::class.java)
        val targetRepository = mock(WorkoutRepository::class.java)
        `when`(sourceRepository.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(targetRepository.platform()).thenReturn(Platform.INTERVALS)
        val sourceData = ExternalData.empty().withTrainingPeaks("123")
        val sourceWorkout = Workout(WorkoutDetails(TrainingType.BIKE, "Workout", null, null, null, sourceData), date, null)
        val conflict = Workout(
            WorkoutDetails(TrainingType.BIKE, "Workout", "//////////\ntrainingPeaksId=123", null, null,
                ExternalData.empty().withIntervals("42").withTrainingPeaks("456")),
            date.minusDays(1), null, protectedFromTrainerRoadSync = true, intervalsExternalId = "tp2i:v1:tp:456",
        )
        `when`(sourceRepository.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(sourceWorkout))
        `when`(targetRepository.getWorkoutsForReconciliation(date, date)).thenReturn(emptyList())
        `when`(targetRepository.getOtherWorkoutsForReconciliation(date, date)).thenReturn(listOf(conflict))
        val request = CopyFromCalendarToCalendarRequest(date, date, listOf(TrainingType.BIKE), true,
            Platform.TRAINING_PEAKS, Platform.INTERVALS, trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING)
        val result = WorkoutService(listOf(sourceRepository, targetRepository), emptyList()).previewTrainerRoadSync(request)
        assertEquals(0, result.copied)
        assertEquals(SkippedSyncReason.PROTECTED_EVENT, result.skippedWorkouts.single().reason)
    }

    @Test
    fun `reports each missing occurrence even when the workout and date still match`() {
        fun occurrence(id: String) = workout("123").let {
            it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity(id)))
        }
        val current = occurrence("current")
        val matched = target(current, "41").copy(intervalsExternalId = "tp2i:v1:tr:current")
        val stale = target(occurrence("old"), "42").copy(intervalsExternalId = "tp2i:v1:tr:old")
        val service = service()
        org.mockito.Mockito.doReturn(TrainerRoadReconciliationSource(listOf(current), emptyList()))
            .`when`(source).getTrainerRoadReconciliationSource(date, date)
        `when`(target.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(matched, stale))
        `when`(target.hasExplicitTrainerRoadId(matched)).thenReturn(true)
        `when`(target.hasExplicitTrainerRoadId(stale)).thenReturn(true)

        val result = service.previewTrainerRoadSync(request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true))

        assertEquals(1, result.skipped)
        assertEquals(SkippedSyncReason.UNVERIFIED_SOURCE_DELETION, result.skippedWorkouts.single().reason)
        assertEquals(listOf("42"), result.skippedWorkouts.single().intervalsIds)
        assertEquals("old", result.skippedWorkouts.single().sourceEventId)
        assertEquals(0, result.removed)
    }

    @Test
    fun `preview confirmation ignores source ordering for distinct occurrences`() {
        fun occurrence(id: String) = workout("123").let {
            it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity(id)))
        }
        val first = occurrence("first")
        val second = occurrence("second")
        val service = service()
        org.mockito.Mockito.doReturn(
            TrainerRoadReconciliationSource(listOf(first, second), emptyList()),
            TrainerRoadReconciliationSource(listOf(second, first), emptyList()),
        ).`when`(source).getTrainerRoadReconciliationSource(date, date)
        val request = request().copy(trainerRoadSyncMode = TrainerRoadSyncMode.ADD_MISSING)
        val preview = service.previewTrainerRoadSync(request)

        val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))

        assertEquals(preview.previewActions, result.previewActions)
        assertEquals(listOf("first", "second"), result.previewActions.map { it.sourceEventId })
        assertEquals(2, result.copied)
    }

    @Test
    fun `skips conflicting TrainingPeaks occurrences in both sync modes`() {
        for (mode in listOf(TrainerRoadSyncMode.ADD_MISSING, TrainerRoadSyncMode.MIRROR)) {
            val sourceWorkout = workout("123").let {
                it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity("new")))
            }
            val existing = sourceWorkout.copy(details = sourceWorkout.details.copy(
                externalData = sourceWorkout.details.externalData.withTrainingPeaks("42").withTrainerRoadActivity("old"),
            ))
            val sourceRepository = mock(WorkoutRepository::class.java)
            val targetRepository = mock(WorkoutRepository::class.java)
            `when`(sourceRepository.platform()).thenReturn(Platform.TRAINER_ROAD)
            `when`(targetRepository.platform()).thenReturn(Platform.TRAINING_PEAKS)
            `when`(sourceRepository.getTrainerRoadReconciliationSource(date, date))
                .thenReturn(TrainerRoadReconciliationSource(listOf(sourceWorkout), emptyList()))
            `when`(targetRepository.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
            `when`(targetRepository.hasExplicitTrainerRoadId(existing)).thenReturn(true)
            val request = request().copy(targetPlatform = Platform.TRAINING_PEAKS, trainerRoadSyncMode = mode, allowStaleRemoval = true)

            val result = WorkoutService(listOf(sourceRepository, targetRepository), emptyList()).copyWorkoutsC2C(request)

            assertEquals(1, result.skipped)
            assertEquals(SkippedSyncReason.CONFLICTING_TRAINERROAD_OCCURRENCE_ID, result.skippedWorkouts.single().reason)
            assertEquals("new", result.skippedWorkouts.single().sourceEventId)
            assertEquals(listOf("old"), result.skippedWorkouts.single().targetEventIds)
            verify(targetRepository, never()).updateSyncedWorkout(sourceWorkout, existing)
            verify(targetRepository, never()).deleteSyncedWorkout(existing)
        }
    }

    @Test
    fun `reports a late occurrence conflict and continues safe additions`() {
        val changed = workout("1").let {
            it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity("new")))
        }
        val additional = workout("2")
        val existing = changed.copy(details = changed.details.copy(externalData = changed.details.externalData.withTrainingPeaks("42")))
        val sourceRepository = mock(WorkoutRepository::class.java)
        val targetRepository = mock(WorkoutRepository::class.java)
        `when`(sourceRepository.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(targetRepository.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(sourceRepository.getTrainerRoadReconciliationSource(date, date))
            .thenReturn(TrainerRoadReconciliationSource(listOf(changed, additional), emptyList()))
        `when`(targetRepository.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        `when`(targetRepository.hasExplicitTrainerRoadId(existing)).thenReturn(true)
        doThrow(TrainerRoadOccurrenceConflictException("changed-remotely"))
            .`when`(targetRepository).updateSyncedWorkout(changed, existing)
        val request = request().copy(targetPlatform = Platform.TRAINING_PEAKS,
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)

        val result = WorkoutService(listOf(sourceRepository, targetRepository), emptyList()).copyWorkoutsC2C(request)

        assertEquals(1, result.copied)
        assertEquals(0, result.updated)
        assertEquals(1, result.skipped)
        assertEquals(listOf("changed-remotely"), result.skippedWorkouts.single().targetEventIds)
        verify(targetRepository).saveTrainerRoadWorkoutsToCalendar(listOf(additional))
    }

    @Test
    fun `a preflight occurrence conflict invalidates the confirmed preview`() {
        val sourceWorkout = workout("1").let {
            it.copy(details = it.details.copy(externalData = it.details.externalData.withTrainerRoadActivity("original")))
        }
        val existing = sourceWorkout.copy(details = sourceWorkout.details.copy(
            externalData = sourceWorkout.details.externalData.withTrainingPeaks("42"),
        ))
        val sourceRepository = mock(WorkoutRepository::class.java)
        val targetRepository = mock(WorkoutRepository::class.java)
        `when`(sourceRepository.platform()).thenReturn(Platform.TRAINER_ROAD)
        `when`(targetRepository.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(sourceRepository.getTrainerRoadReconciliationSource(date, date))
            .thenReturn(TrainerRoadReconciliationSource(listOf(sourceWorkout), emptyList()))
        `when`(targetRepository.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(existing))
        `when`(targetRepository.hasExplicitTrainerRoadId(existing)).thenReturn(true)
        org.mockito.Mockito.doNothing().doThrow(TrainerRoadOccurrenceConflictException("changed"))
            .`when`(targetRepository).validateSyncedUpdates(Platform.TRAINER_ROAD, listOf(sourceWorkout to existing))
        val request = request().copy(targetPlatform = Platform.TRAINING_PEAKS,
            trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR, allowStaleRemoval = true)
        val service = WorkoutService(listOf(sourceRepository, targetRepository), emptyList())
        val preview = service.previewTrainerRoadSync(request)

        assertThrows(PlatformException::class.java) {
            service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions, expectedUnidentifiedActivityDates = emptyList()))
        }
        verify(targetRepository, never()).updateSyncedWorkout(sourceWorkout, existing)
        verify(targetRepository, never()).saveTrainerRoadWorkoutsToCalendar(org.mockito.ArgumentMatchers.anyList())
    }

    private fun request() = CopyFromCalendarToCalendarRequest(
        date, date, listOf(TrainingType.BIKE), true, Platform.TRAINER_ROAD, Platform.INTERVALS,
        removeStaleTrainerRoad = false,
    )

    private fun workout(id: String, type: TrainingType = TrainingType.BIKE) = Workout(
        WorkoutDetails(type, "Workout $id", null, null, null, ExternalData.empty().withTrainerRoad(id)),
        date,
        null,
    )

    private fun target(workout: Workout, eventId: String, name: String = workout.details.name, clearId: Boolean = true): Workout {
        val result = workout.copy(details = workout.details.copy(name = name, externalData = workout.details.externalData.withIntervals(eventId)))
        `when`(target.hasExplicitTrainerRoadId(result)).thenReturn(clearId)
        return result
    }

    @Test
    fun `reverse sync does not recreate a workout referenced by the Intervals source`() {
        val intervals = mock(WorkoutRepository::class.java)
        val trainingPeaks = mock(WorkoutRepository::class.java)
        `when`(intervals.platform()).thenReturn(Platform.INTERVALS)
        `when`(trainingPeaks.platform()).thenReturn(Platform.TRAINING_PEAKS)
        val sourceWorkout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    null,
                    null,
                    null,
                    ExternalData.empty().withIntervals("42").withTrainingPeaks("99"),
                ),
                date,
                null,
            )
        val original =
            sourceWorkout.copy(
                details = sourceWorkout.details.copy(externalData = ExternalData.empty().withTrainingPeaks("99")),
            )
        `when`(intervals.getWorkoutsForReconciliationSource(date, date, listOf(TrainingType.BIKE)))
            .thenReturn(listOf(sourceWorkout))
        val service = WorkoutService(listOf(intervals, trainingPeaks), emptyList())

        for (targets in listOf(listOf(original), emptyList())) {
            `when`(trainingPeaks.getWorkoutsForReconciliation(date, date)).thenReturn(targets)
            for (mode in listOf(TrainerRoadSyncMode.ADD_MISSING, TrainerRoadSyncMode.MIRROR)) {
                val request =
                    request().copy(
                        sourcePlatform = Platform.INTERVALS,
                        targetPlatform = Platform.TRAINING_PEAKS,
                        trainerRoadSyncMode = mode,
                        allowStaleRemoval = mode == TrainerRoadSyncMode.MIRROR,
                    )
                val preview = service.previewTrainerRoadSync(request)

                assertEquals(0, preview.copied)
                assertEquals(0, preview.updated)
                assertEquals(0, preview.removed)
                assertEquals(1, preview.skipped)
                assertEquals(SkippedSyncReason.REFERENCED_TRAININGPEAKS_WORKOUT, preview.skippedWorkouts.single().reason)
                assertEquals(listOf("99"), preview.skippedWorkouts.single().trainingPeaksIds)

                val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))
                assertEquals(preview, result)
            }
        }
        verify(trainingPeaks, never()).updateSyncedWorkout(sourceWorkout, original, Platform.INTERVALS)
        verify(trainingPeaks, never()).deleteSyncedWorkout(original, Platform.INTERVALS)
    }

    @Test
    fun `a replaced TrainingPeaks source with a shared occurrence requires review`() {
        val trainingPeaks = mock(WorkoutRepository::class.java)
        val intervals = mock(WorkoutRepository::class.java)
        `when`(trainingPeaks.platform()).thenReturn(Platform.TRAINING_PEAKS)
        `when`(intervals.platform()).thenReturn(Platform.INTERVALS)
        val replacement =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    null,
                    null,
                    null,
                    ExternalData.empty().withTrainingPeaks("102").withTrainerRoadActivity("occurrence-1"),
                ),
                date,
                null,
            )
        val oldData =
            ExternalData
                .empty()
                .withTrainingPeaks("101")
                .withIntervals("201")
                .withTrainerRoadActivity("occurrence-1")
        val oldCopy =
            Workout(
                WorkoutDetails(TrainingType.BIKE, "Workout", oldData.toSimpleString(), null, null, oldData),
                date,
                null,
                intervalsExternalId = "tp2i:v1:tp:101",
            )
        `when`(trainingPeaks.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(replacement))
        `when`(intervals.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(oldCopy))
        val service = WorkoutService(listOf(trainingPeaks, intervals), emptyList())
        for (mode in listOf(TrainerRoadSyncMode.ADD_MISSING, TrainerRoadSyncMode.MIRROR)) {
            val request =
                request().copy(
                    sourcePlatform = Platform.TRAINING_PEAKS,
                    targetPlatform = Platform.INTERVALS,
                    trainerRoadSyncMode = mode,
                    allowStaleRemoval = mode == TrainerRoadSyncMode.MIRROR,
                )
            val preview = service.previewTrainerRoadSync(request)
            assertEquals(0, preview.copied)
            assertEquals(0, preview.updated)
            assertTrue(preview.skippedWorkouts.any { it.reason == SkippedSyncReason.PROTECTED_EVENT })
        }
    }

    @Test
    fun `reverse mirror protects a referenced workout with a conflicting source marker`() {
        val intervals = mock(WorkoutRepository::class.java)
        val trainingPeaks = mock(WorkoutRepository::class.java)
        `when`(intervals.platform()).thenReturn(Platform.INTERVALS)
        `when`(trainingPeaks.platform()).thenReturn(Platform.TRAINING_PEAKS)
        val sourceWorkout =
            Workout(
                WorkoutDetails(
                    TrainingType.BIKE,
                    "Workout",
                    null,
                    null,
                    null,
                    ExternalData.empty().withIntervals("42").withTrainingPeaks("99"),
                ),
                date,
                null,
            )
        val original =
            sourceWorkout.copy(
                details = sourceWorkout.details.copy(externalData = ExternalData.empty().withTrainingPeaks("99").withIntervals("55")),
            )
        `when`(intervals.getWorkoutsForReconciliationSource(date, date, listOf(TrainingType.BIKE)))
            .thenReturn(listOf(sourceWorkout))
        `when`(trainingPeaks.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(original))
        `when`(trainingPeaks.hasExplicitSyncId(original, Platform.INTERVALS)).thenReturn(true)
        val service = WorkoutService(listOf(intervals, trainingPeaks), emptyList())
        val request =
            request().copy(
                sourcePlatform = Platform.INTERVALS,
                targetPlatform = Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )
        val preview = service.previewTrainerRoadSync(request)

        assertEquals(0, preview.copied)
        assertEquals(0, preview.updated)
        assertEquals(0, preview.removed)
        assertTrue(preview.skipped > 0)
        val result = service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions))
        assertEquals(preview, result)
        verify(trainingPeaks, never()).deleteSyncedWorkout(original, Platform.INTERVALS)
    }

    @Test
    fun `reverse mirror does not update a target referenced by a different source`() {
        val intervals = mock(WorkoutRepository::class.java)
        val trainingPeaks = mock(WorkoutRepository::class.java)
        `when`(intervals.platform()).thenReturn(Platform.INTERVALS)
        `when`(trainingPeaks.platform()).thenReturn(Platform.TRAINING_PEAKS)
        val details = WorkoutDetails(TrainingType.BIKE, "Workout", null, null, null, ExternalData.empty())
        val referencingSource =
            Workout(details.copy(externalData = ExternalData.empty().withIntervals("42").withTrainingPeaks("99")), date, null)
        val otherSource = Workout(details.copy(externalData = ExternalData.empty().withIntervals("55")), date, null)
        val original =
            Workout(details.copy(externalData = ExternalData.empty().withTrainingPeaks("99").withIntervals("55")), date, null)
        `when`(intervals.getWorkoutsForReconciliationSource(date, date, listOf(TrainingType.BIKE)))
            .thenReturn(listOf(referencingSource, otherSource))
        `when`(trainingPeaks.getWorkoutsForReconciliation(date, date)).thenReturn(listOf(original))
        `when`(trainingPeaks.hasExplicitSyncId(original, Platform.INTERVALS)).thenReturn(true)
        val service = WorkoutService(listOf(intervals, trainingPeaks), emptyList())
        val request =
            request().copy(
                sourcePlatform = Platform.INTERVALS,
                targetPlatform = Platform.TRAINING_PEAKS,
                trainerRoadSyncMode = TrainerRoadSyncMode.MIRROR,
                allowStaleRemoval = true,
            )
        val preview = service.previewTrainerRoadSync(request)

        assertEquals(0, preview.copied)
        assertEquals(0, preview.updated)
        assertEquals(0, preview.removed)
        assertEquals(2, preview.skipped)
        assertEquals(preview, service.copyWorkoutsC2C(request.copy(expectedActions = preview.previewActions)))
        verify(trainingPeaks, never()).updateSyncedWorkout(otherSource, original, Platform.INTERVALS)
        verify(trainingPeaks, never()).deleteSyncedWorkout(original, Platform.INTERVALS)
    }
}
