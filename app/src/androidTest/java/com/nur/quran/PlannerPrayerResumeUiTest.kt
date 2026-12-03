package com.nur.quran

import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nur.quran.data.planner.*
import com.nur.quran.ui.components.planner.PlanTodayTab
import com.nur.quran.ui.screens.PlannerReaderScreen
import com.nur.quran.ui.viewmodels.PlannerViewModel
import com.nur.quran.ui.viewmodels.SurahViewModel
import com.nur.quran.data.repository.QuranRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PlannerPrayerResumeUiTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString() == label) return node
        for (i in 0 until node.childCount) find(node.getChild(i),label)?.let { return it }
        return null
    }

    @Test fun futureDayAndSavedPageCannotBypassTheCurrentPrayerInTheReader() = runBlocking {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: PlannerViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[PlannerViewModel::class.java] }
            val repository = vm.javaClass.getDeclaredField("repository").apply { isAccessible = true }.get(vm) as QuranRepository
            val mutex = vm.javaClass.getDeclaredField("plannerMutationMutex").apply { isAccessible = true }.get(vm) as Mutex
            val oldPlans = repository.getAllPlans()
            val oldId = repository.getActivePlannerId()
            val plan = PlannerEngine.buildReadingPlanner("page", 2, PlannerEngine.formatPlannerDate(), 1, 22, chapters = emptyList())
                .copy(assignmentReadPages = mapOf(1 to listOf(1, 2, 4, 5)), lastReadPage = 20)
            suspend fun awaitNode(label: String): AccessibilityNodeInfo = withTimeout(15000) {
                var node = find(instrumentation.uiAutomation.rootInActiveWindow, label)
                while (node == null) { delay(100); node = find(instrumentation.uiAutomation.rootInActiveWindow, label) }
                node
            }
            try {
                scenario.onActivity { vm.setActivePlan(plan) }
                withTimeout(15000) { while (vm.activePlan.value?.id != plan.id) delay(50) }
                scenario.onActivity { activity -> activity.setContent {
                    PlannerReaderScreen(2, vm, ViewModelProvider(activity)[SurahViewModel::class.java], {})
                } }
                val page = awaitNode("Page 3 / 11")
                var button: AccessibilityNodeInfo? = page
                while (button != null && !button.isClickable) button = button.parent
                assertTrue(button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                awaitNode("Jump to Page")
                awaitNode("Assignment range: 1 – 3")
                assertFalse(PlannerEngine.getAssignmentProgress(vm.activePlan.value!!, plan.assignments.first()).isComplete)
                assertEquals(3, PlannerEngine.getAssignmentReadingPageLimit(vm.activePlan.value!!, plan.assignments.first()))
            } finally {
                mutex.withLock { repository.savePlannerSelection(oldPlans, oldId) }
            }
        }
    }

    @Test fun resumeBelongsToTheEarliestUnfinishedPrayer() {
        val plan = PlannerEngine.buildReadingPlanner("page",1,PlannerEngine.formatPlannerDate(),1,11,chapters=emptyList())
            .copy(assignmentReadPages=mapOf(1 to listOf(1,2,4,5)),lastReadPage=6)
        val assignment = plan.assignments[0]
        val progress = PlannerEngine.getAssignmentProgress(plan,assignment)
        val clicks = AtomicInteger()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlanTodayTab(plan,assignment,36,progress.readPagesCount,11,"Pages",14,
                        PlannerEngine.buildPrayerSlots(plan,assignment,null),
                        { clicks.incrementAndGet() }, {}, {}, {})
                }
            } } }
            var resume: AccessibilityNodeInfo? = null
            fun scroll(node: AccessibilityNodeInfo?): Boolean {
                if (node == null) return false
                if (node.isScrollable && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
                for (i in 0 until node.childCount) if (scroll(node.getChild(i))) return true
                return false
            }
            repeat(100) { attempt ->
                if (resume == null) {
                    resume = find(instrumentation.uiAutomation.rootInActiveWindow,"Resume")
                    if (resume == null) {
                        if (attempt % 5 == 4) scroll(instrumentation.uiAutomation.rootInActiveWindow)
                        Thread.sleep(100)
                    }
                }
            }
            assertNotNull("Resume action must exist",resume)
            val fajr = find(instrumentation.uiAutomation.rootInActiveWindow,"Fajr")
            assertNotNull("Fajr card must be visible with Resume",fajr)
            val buttonBounds = android.graphics.Rect().also { resume!!.getBoundsInScreen(it) }
            val fajrBounds = android.graphics.Rect().also { fajr!!.getBoundsInScreen(it) }
            val tolerance = instrumentation.targetContext.resources.displayMetrics.density * 48
            assertTrue("Resume must align with unfinished Fajr",kotlin.math.abs(buttonBounds.centerY()-fajrBounds.centerY()) < tolerance)
            var button = resume
            while (button != null && !button!!.isClickable) button = button!!.parent
            assertTrue(button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
            repeat(20) { if (clicks.get()==0) Thread.sleep(50) }
            assertEquals(1,clicks.get())
            val shot = instrumentation.uiAutomation.takeScreenshot()
            java.io.File(instrumentation.targetContext.cacheDir,"planner-prayer-resume.png").outputStream().use {
                shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
        }
    }
}
