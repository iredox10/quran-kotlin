package com.nur.quran.data.planner

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class PlannerSequentialProgressTest {
    private fun plan() = PlannerEngine.buildReadingPlanner("page", 2, "2026-11-09", 1, 22, chapters = emptyList())
    private fun slots(p: ReadingPlan, prayers: List<String> = PRAYER_NAMES) =
        PlannerEngine.buildPrayerSlots(p, p.assignments.first(), null, activePrayers = prayers)

    @Test fun lastPageAndLaterPrayerPagesCannotBeMarkedBeforeEarlierPages() {
        val initial = plan()
        for (page in 2..11) assertEquals(initial, PlannerReadingProgress.markPageRead(initial, 1, page))
        assertEquals(1, PlannerEngine.getAssignmentReadingPageLimit(initial, initial.assignments.first()))
        val first = PlannerReadingProgress.markPageRead(initial, 1, 1)
        assertEquals(first, PlannerReadingProgress.markPageRead(first, 1, 4))
        assertEquals("Fajr", slots(first).single { it.status == "current" }.name)
    }

    @Test fun nextPrayerUnlocksOnlyAfterTheWholeCurrentPrayer() {
        var current = plan()
        for (page in 1..2) {
            current = PlannerReadingProgress.markPageRead(current, 1, page)
            assertEquals("Fajr", slots(current).single { it.status == "current" }.name)
            assertEquals("locked", slots(current).first { it.name == "Dhuhr" }.status)
        }
        current = PlannerReadingProgress.markPageRead(current, 1, 3)
        assertEquals("completed", slots(current).first().status)
        assertEquals("Dhuhr", slots(current).single { it.status == "current" }.name)
        assertEquals(4, PlannerEngine.getAssignmentReadingPageLimit(current, current.assignments.first()))
    }

    @Test fun aMultiPagePortionCannotCompleteByMarkingOnlyItsFinalPage() {
        val initial = plan()
        val assignment = initial.assignments.first().copy(items = listOf(
            initial.assignments.first().items.first().copy(rangeValue = "1-3", pageStart = 1, pageEnd = 3),
            initial.assignments.first().items[3].copy(rangeValue = "4-11", pageStart = 4, pageEnd = 11)
        ))
        val scoped = initial.copy(assignments = listOf(assignment))
        assertEquals(scoped, PlannerReadingProgress.markPageRead(scoped, 1, 3))
        var current = scoped
        for (page in 1..2) current = PlannerReadingProgress.markPageRead(current, 1, page)
        assertEquals("Fajr", slots(current).single { it.status == "current" }.name)
        assertEquals(current, PlannerReadingProgress.markPageRead(current, 1, 4))
        current = PlannerReadingProgress.markPageRead(current, 1, 3)
        assertEquals("Asr", slots(current).single { it.status == "current" }.name)
    }

    @Test fun rebalancedNoncontiguousWorkResumesAtAnAssignedPage() {
        val initial = plan()
        val assignment = initial.assignments.first().copy(pageEnd = 3,
            items = initial.assignments.first().items.filter { it.pageStart in listOf(1, 3) })
        val current = initial.copy(assignments = listOf(assignment), assignmentReadPages = mapOf(1 to listOf(1)))
        assertEquals(3, PlannerEngine.getAssignmentReadingResumePage(current, assignment))
        assertFalse(PlannerEngine.canReadPage(current, assignment, 2))
        assertEquals(current, PlannerReadingProgress.markPageRead(current, 1, 2))
    }

    @Test fun laterPrayerAndItemCompletionCallsCannotSkipCurrentWork() {
        val initial = plan()
        val dhuhr = slots(initial)[1]
        assertEquals(initial, PlannerReadingProgress.setPrayerSlotCompleted(initial, 1, dhuhr.slotStart, dhuhr.slotEnd, true))
        assertEquals(initial, PlannerReadingProgress.completeItem(initial, 1, "4"))
        assertEquals(initial, PlannerReadingProgress.markPageRead(initial, 2, 12))
        assertEquals(initial, PlannerReadingProgress.completeItem(initial, 2, "12"))
        assertFalse(PlannerEngine.canReadAssignment(initial, initial.assignments[1]))
    }

    @Test fun legacyAndCloudPositionsDoNotUnlockLaterPrayersOrDays() {
        val old = plan().copy(lastReadPage = 20, lastReadVerseKey = "2:100",
            assignmentReadPages = mapOf(1 to listOf(1, 2, 4, 5)))
        val restored = PlannerEngine.parseReadingPlan(Gson().toJson(old), Gson())!!
        assertEquals(1, PlannerEngine.getResumeAssignment(restored)?.dayNumber)
        assertEquals(3, PlannerEngine.getAssignmentReadingResumePage(restored, restored.assignments.first()))
        assertEquals("Fajr", slots(restored).single { it.status == "current" }.name)
        assertEquals("locked", slots(restored).first { it.name == "Asr" }.status)
        assertEquals(3, PlannerOutsideReadings.currentPage(restored))
        assertThrows(IllegalArgumentException::class.java) {
            PlannerOutsideReadings.lastPage(restored, 6, 1, true)
        }
    }

    @Test fun customPrayerSelectionAndEmptySlotsStillFollowTheFirstIncompletePortion() {
        val initial = plan().copy(lastReadPage = 10)
        assertEquals("Dhuhr", slots(initial, listOf("Isha", "Dhuhr")).single { it.status == "current" }.name)
        val short = PlannerEngine.buildReadingPlanner("page", 1, "2026-11-09", 1, 2, chapters = emptyList())
        val first = PlannerReadingProgress.markPageRead(short, 1, 1)
        assertEquals("Asr", slots(first).single { it.status == "current" }.name)
    }

    @Test fun finishingADayUnlocksTheNextDayAndCompletedPagesRemainReviewable() {
        var current = plan()
        for (page in 1..11) current = PlannerReadingProgress.markPageRead(current, 1, page)
        assertTrue(PlannerEngine.getAssignmentProgress(current, current.assignments.first()).isComplete)
        assertTrue(PlannerEngine.canReadAssignment(current, current.assignments.first()))
        assertTrue(PlannerEngine.canReadAssignment(current, current.assignments[1]))
        assertEquals(2, PlannerEngine.getResumeAssignment(current)?.dayNumber)
        assertEquals(11, PlannerEngine.getAssignmentReadingPageLimit(current, current.assignments.first()))
        val next = PlannerReadingProgress.markPageRead(current, 2, 12)
        assertEquals(listOf(12), next.assignmentReadPages[2])
        val undone = PlannerReadingProgress.setPrayerSlotCompleted(next, 1, 0, 3, false)
        assertEquals("Fajr", slots(undone).single { it.status == "current" }.name)
        assertFalse(PlannerEngine.canReadAssignment(undone, undone.assignments[1]))
        assertEquals(undone, PlannerReadingProgress.markPageRead(undone, 2, 13))
    }
}
