package com.nur.quran.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nur.quran.data.db.entities.BookmarkEntity
import com.nur.quran.data.db.entities.ChapterEntity
import com.nur.quran.data.planner.*
import com.nur.quran.data.repository.QuranRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@HiltViewModel
class PlannerViewModel @Inject constructor(
    private val repository: QuranRepository,
    val reminders: com.nur.quran.data.reminders.PlannerReminderCoordinator,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {

    suspend fun selectPlannerForResume(planId: String, day: Int): Boolean = plannerMutationMutex.withLock {
        refreshPlannerData()
        val plan = _allPlans.value.firstOrNull { it.id == planId && it.assignments.any { a -> a.dayNumber == day } }
            ?: return@withLock false
        persistActivePlan(plan)
        true
    }

    /** Notification links must never reopen a different plan or a completed portion. */
    suspend fun prepareReminderTarget(key: String): Int? = plannerMutationMutex.withLock {
        refreshPlannerData()
        val target = reminders.target(key) ?: return@withLock null
        val plan = _activePlan.value?.takeIf { it.id == target.planId } ?: return@withLock null
        val assignment = PlannerEngine.getResumeAssignment(plan) ?: return@withLock null
        val page = PlannerEngine.getAssignmentReadingResumePage(plan, assignment)
        persistActivePlan(plan.copy(lastReadPage = page, lastReadVerseKey = null))
        reminders.cancelVisible(key)
        assignment.dayNumber
    }

    private val plannerPrefs by lazy {
        appContext.getSharedPreferences("PlannerSettings", android.content.Context.MODE_PRIVATE)
    }

    private val _activePlan = MutableStateFlow<ReadingPlan?>(null)
    val activePlan: StateFlow<ReadingPlan?> = _activePlan.asStateFlow()

    private val _allPlans = MutableStateFlow<List<ReadingPlan>>(emptyList())
    val allPlans: StateFlow<List<ReadingPlan>> = _allPlans.asStateFlow()

    private val _activePlannerId = MutableStateFlow<String?>(null)
    val activePlannerId: StateFlow<String?> = _activePlannerId.asStateFlow()

    private val _archivedPlans = MutableStateFlow<List<ReadingPlan>>(emptyList())
    val archivedPlans: StateFlow<List<ReadingPlan>> = _archivedPlans.asStateFlow()

    private val _prayerTimings = MutableStateFlow<PrayerTimings?>(null)
    val prayerTimings: StateFlow<PrayerTimings?> = _prayerTimings.asStateFlow()

    private val _chapters = MutableStateFlow<List<ChapterEntity>>(emptyList())
    val chapters: StateFlow<List<ChapterEntity>> = _chapters.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkEntity>> = _bookmarks.asStateFlow()

    // ── Per-plan highlights (web: plannerBookmarks) ─────────────────────
    private val _plannerBookmarks = MutableStateFlow<List<PlannerBookmark>>(emptyList())
    val plannerBookmarks: StateFlow<List<PlannerBookmark>> = _plannerBookmarks.asStateFlow()

    // ── Per-plan reading timers, day -> total seconds (web: plannerSessionTimers)
    // Active-plan view — derived from [_sessionTimersByPlan]; collectors keep working unchanged.
    private val _sessionTotals = MutableStateFlow<Map<Int, Long>>(emptyMap())
    val sessionTotals: StateFlow<Map<Int, Long>> = _sessionTotals.asStateFlow()

    // ── PlanId-keyed extras (web parity: plannerReflections / plannerBookmarks / plannerSessionTimers)
    // Web holds these as { [plannerId]: ... } maps for ALL plans at once. The
    // active-plan flows above stay as derived views so every existing function
    // signature and every screen collector keeps working unchanged.
    // Web: plannerReflections[plannerId][dayNumber] = { text, createdAt }.
    private val _reflectionEntriesByPlan =
        MutableStateFlow<Map<String, Map<Int, PlannerReflection>>>(emptyMap())
    val plannerReflectionsByPlan: StateFlow<Map<String, Map<Int, String>>> = _reflectionEntriesByPlan
        .map { outer -> outer.mapValues { (_, days) -> days.mapValues { it.value.text } } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val _plannerBookmarksByPlan = MutableStateFlow<Map<String, List<PlannerBookmark>>>(emptyMap())
    val plannerBookmarksByPlan: StateFlow<Map<String, List<PlannerBookmark>>> = _plannerBookmarksByPlan.asStateFlow()

    // Web: plannerSessionTimers[plannerId][dayNumber] = { startedAt, totalSeconds }.
    private val _sessionTimersByPlan =
        MutableStateFlow<Map<String, Map<Int, PlannerSessionTimer>>>(emptyMap())
    val sessionTimersByPlan: StateFlow<Map<String, Map<Int, PlannerSessionTimer>>> =
        _sessionTimersByPlan.asStateFlow()

    // Seconds-only view of the timer store, kept for existing collectors.
    val sessionTotalsByPlan: StateFlow<Map<String, Map<Int, Long>>> = _sessionTimersByPlan
        .map { outer -> outer.mapValues { (_, days) -> days.mapValues { it.value.totalSeconds } } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    // Session-only timer start stamps, keyed by plan like web startedAt (never persisted).
    private val _timerStartedAtByPlan = MutableStateFlow<Map<String, Map<Int, Long?>>>(emptyMap())

    // ── Planner settings (same SharedPreferences file the UI already uses)
    private val _useDeviceLocation = MutableStateFlow(false)
    val useDeviceLocation: StateFlow<Boolean> = _useDeviceLocation.asStateFlow()

    private val _activePrayers = MutableStateFlow<List<String>>(PRAYER_NAMES)
    val activePrayers: StateFlow<List<String>> = _activePrayers.asStateFlow()

    // ── Prayer reading preference (web: prayerSettings.readPreference, default 'after')
    private val _readPreference = MutableStateFlow("after")
    val readPreference: StateFlow<String> = _readPreference.asStateFlow()

    // ── Intention prompt (web: intentionPromptEnabled, default true)
    private val _useIntentionPrompt = MutableStateFlow(true)
    val useIntentionPrompt: StateFlow<Boolean> = _useIntentionPrompt.asStateFlow()

    private var extrasPlanId: String? = null

    // A cache refresh must not overwrite a local edit between publishing it and
    // persisting it. Selection and schedule mutations share the same lock.
    private val plannerMutationMutex = Mutex()

    private val plannerPreferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        _activePrayers.value = plannerPrefs.getStringSet("active_prayers", null)
            ?.filter { PRAYER_NAMES.contains(it) }
            ?.sortedBy { PRAYER_NAMES.indexOf(it) }
            ?.takeIf { it.isNotEmpty() } ?: PRAYER_NAMES
        _readPreference.value = plannerPrefs.getString("reading_preference", "after")
            ?.takeIf { it == "before" || it == "after" || it == "split" } ?: "after"
        _useIntentionPrompt.value = plannerPrefs.getBoolean("show_intention_prompt", true)
    }

    override fun onCleared() {
        plannerPrefs.unregisterOnSharedPreferenceChangeListener(plannerPreferenceListener)
        super.onCleared()
    }

    init {
        _useDeviceLocation.value = plannerPrefs.getBoolean("use_device_location", false)
        _activePrayers.value = plannerPrefs.getStringSet("active_prayers", null)
            ?.filter { PRAYER_NAMES.contains(it) }
            ?.sortedBy { PRAYER_NAMES.indexOf(it) }
            ?.takeIf { it.isNotEmpty() } ?: PRAYER_NAMES
        _readPreference.value = plannerPrefs.getString("reading_preference", "after")
            ?.takeIf { it == "before" || it == "after" || it == "split" } ?: "after"
        // Same key the screens already read/write ("show_intention_prompt") so both stay in sync.
        _useIntentionPrompt.value = plannerPrefs.getBoolean("show_intention_prompt", true)
        plannerPrefs.registerOnSharedPreferenceChangeListener(plannerPreferenceListener)
        loadData()
        if (_useDeviceLocation.value) {
            refreshPrayerTimingsWithDeviceLocation()
        } else {
            fetchPrayerTimings()
        }
    }

    /** Push the keyed-map entries for [planId] into the derived active-plan views. */
    private fun refreshActiveExtrasViews(planId: String?) {
        _plannerBookmarks.value = _plannerBookmarksByPlan.value[planId] ?: emptyList()
        val timers = _sessionTimersByPlan.value[planId] ?: emptyMap()
        _sessionTotals.value = timers.mapValues { it.value.totalSeconds }
        _timerStartedAt.value = _timerStartedAtByPlan.value[planId] ?: emptyMap()
    }

    /** dayNumber -> startedAt for the days that currently hold a start stamp. */
    private fun Map<Int, PlannerSessionTimer>.timerStarts(): Map<Int, Long?> =
        mapNotNull { (dayNumber, timer) -> timer.startedAt?.let { dayNumber to it } }.toMap()

    /**
     * Load per-plan extras when the active plan changes (web: plannerBookmarks /
     * plannerSessionTimers are planId-keyed maps held for ALL plans).
     * Entries already in the maps are reused; missing ones load from the
     * repository once, then the active-plan views are re-derived.
     */
    private fun loadPlanExtras(planId: String?) {
        if (planId == extrasPlanId) {
            refreshActiveExtrasViews(planId)
            return
        }
        extrasPlanId = planId
        if (planId == null) {
            refreshActiveExtrasViews(null)
            return
        }
        // Fast path: maps already hold this plan (preloaded or written this session).
        // Unlike before, timer start stamps for OTHER plans are preserved — web
        // keeps startedAt per planId, so peeking at another plan must not kill a
        // running timer.
        val haveBookmarks = _plannerBookmarksByPlan.value.containsKey(planId)
        val haveTotals = _sessionTimersByPlan.value.containsKey(planId)
        val haveReflections = _reflectionEntriesByPlan.value.containsKey(planId)
        refreshActiveExtrasViews(planId)
        if (haveBookmarks && haveTotals && haveReflections) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!haveBookmarks) {
                try {
                    val loaded = repository.getPlannerBookmarks(planId)
                    _plannerBookmarksByPlan.value = _plannerBookmarksByPlan.value + (planId to loaded)
                    if (planId == _activePlannerId.value) _plannerBookmarks.value = loaded
                } catch (_: Exception) {}
            }
            if (!haveTotals) {
                try {
                    val loaded = repository.getPlannerSessionTimers(planId)
                    _sessionTimersByPlan.value = _sessionTimersByPlan.value + (planId to loaded)
                    // Web keeps startedAt persisted, so restore it — an in-memory
                    // stamp for the same day always wins.
                    val inMemory = _timerStartedAtByPlan.value[planId] ?: emptyMap()
                    val starts = loaded.timerStarts() + inMemory
                    _timerStartedAtByPlan.value = _timerStartedAtByPlan.value + (planId to starts)
                    if (planId == _activePlannerId.value) _timerStartedAt.value = starts
                } catch (_: Exception) {}
            }
            if (!haveReflections) {
                try {
                    val loaded = repository.getPlannerReflections(planId)
                    _reflectionEntriesByPlan.value = _reflectionEntriesByPlan.value + (planId to loaded)
                } catch (_: Exception) {}
            }
        }
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun loadData() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _chapters.value = repository.getChaptersFlow().firstOrNull() ?: emptyList()

            repository.observePlannerCache().debounce(100).collect {
                plannerMutationMutex.withLock { refreshPlannerData() }
            }
        }
        viewModelScope.launch {
            repository.getAllBookmarksFlow().collect { bmList ->
                _bookmarks.value = bmList
            }
        }
    }

    private suspend fun refreshPlannerData() {
        // Read after acquiring the lock: an emission queued behind a local save
        // may describe the old schedule. One Room query gives a coherent selection.
        val selection = repository.parsePlannerSelection(repository.getPlannerCacheSnapshot())
        var all = selection.first
        var actId = selection.second

        if (all.isEmpty()) {
            val oldActive = repository.getActivePlan()

            val migratedPlans = mutableListOf<ReadingPlan>()
            if (oldActive != null) migratedPlans.add(oldActive)

            if (migratedPlans.isNotEmpty()) {
                all = migratedPlans
                actId = oldActive?.id
                repository.savePlannerSelection(all, actId)
            }
        }

        actId = actId?.takeIf { selected -> all.any { it.id == selected } } ?: all.firstOrNull()?.id
        _allPlans.value = all
        _activePlannerId.value = actId
        _activePlan.value = all.find { it.id == actId }
        _archivedPlans.value = repository.getArchivedPlans()
        // Persisted plannerReflections win over the plan-embedded map: the
        // repository is the web-parity source, the embedded map is legacy.
        val historyPlans = (_archivedPlans.value + all).distinctBy { it.id }
        val persistedReflections = historyPlans.mapNotNull { plan ->
            try {
                repository.getPlannerReflections(plan.id).takeIf { it.isNotEmpty() }
                    ?.let { plan.id to it }
            } catch (_: Exception) {
                null
            }
        }.toMap()
        // Migration: seed any plan still missing entries from its embedded
        // assignmentReflections (source before the planId-keyed store).
        val seededReflections = historyPlans
            .filter { it.assignmentReflections.isNotEmpty() }
            .associate { it.id to PlannerWire.reflectionsFromEmbedded(it.assignmentReflections) }
            .filterKeys { persistedReflections[it].isNullOrEmpty() }
        _reflectionEntriesByPlan.value = persistedReflections + seededReflections
        for (id in (historyPlans.map { it.id } + listOfNotNull(actId)).distinct()) {
            _plannerBookmarksByPlan.value = _plannerBookmarksByPlan.value + (id to repository.getPlannerBookmarks(id))
            _sessionTimersByPlan.value = _sessionTimersByPlan.value + (id to repository.getPlannerSessionTimers(id))
        }
        extrasPlanId = actId
        refreshActiveExtrasViews(actId)

    }

    private suspend fun persistActivePlan(plan: ReadingPlan) {
        val previous = _allPlans.value.firstOrNull { it.id == plan.id }
        val updated = if (previous != null && previous.assignments != plan.assignments) {
            plan.copy(assignmentsUpdatedAt = maxOf(System.currentTimeMillis(), previous.assignmentsUpdatedAt + 1))
        } else plan
        val updatedAll = _allPlans.value.toMutableList()
        val index = updatedAll.indexOfFirst { it.id == plan.id }
        if (index != -1) updatedAll[index] = updated else updatedAll.add(updated)
        _allPlans.value = updatedAll
        _activePlannerId.value = plan.id
        _activePlan.value = updated
        repository.savePlannerSelection(updatedAll, plan.id)
        loadPlanExtras(plan.id)
    }

    /** Read after acquiring the lock: queued page/verse writes cannot restore an old snapshot. */
    private fun updateActivePlan(change: (ReadingPlan) -> ReadingPlan) {
        val planId = _activePlan.value?.id ?: return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val current = _activePlan.value?.takeIf { it.id == planId } ?: return@withLock
                val updated = change(current)
                if (updated != current) persistActivePlan(updated)
            }
        }
    }

    fun setActivePlan(plan: ReadingPlan) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock { persistActivePlan(plan) }
        }
    }

    fun switchActivePlan(planId: String) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val plan = _allPlans.value.find { it.id == planId } ?: return@withLock
                _activePlannerId.value = planId
                _activePlan.value = plan
                repository.savePlannerSelection(_allPlans.value, planId)
                loadPlanExtras(planId)
            }
        }
    }

    fun deletePlan(planId: String) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val updatedAll = _allPlans.value.filter { it.id != planId }
                val activeId = _activePlannerId.value.takeIf { id -> updatedAll.any { it.id == id } }
                    ?: updatedAll.firstOrNull()?.id
                _allPlans.value = updatedAll
                _activePlannerId.value = activeId
                _activePlan.value = updatedAll.find { it.id == activeId }
                repository.savePlannerSelection(updatedAll, activeId)
                loadPlanExtras(activeId)
            }
        }
    }

    fun deleteActivePlan() {
        val currentId = _activePlannerId.value ?: return
        deletePlan(currentId)
    }

    fun archiveActivePlan() {
        val current = _activePlan.value ?: return
        archivePlanner(current.id)
    }

    /**
     * Web parity: archivePlanner(planId) archives an arbitrary plan by id
     * (web useAppStore.js:792 — targetId = planId || activePlannerId).
     * archiveActivePlan() keeps its signature and delegates here.
     */
    fun archivePlanner(planId: String? = null) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val targetId = planId ?: _activePlannerId.value ?: return@withLock
                val target = _allPlans.value.find { it.id == targetId }
                    ?: _activePlan.value?.takeIf { it.id == targetId }
                    ?: return@withLock
                // Web parity: archivePlanner stamps archivedAt (`new Date().toISOString()`).
                val archived = target.copy(
                    archivedAt = PlannerWire.isoFromEpochMs(System.currentTimeMillis())
                )
                val updatedArchives = _archivedPlans.value.filterNot { it.id == targetId } + archived
                _archivedPlans.value = updatedArchives
                repository.saveArchivedPlans(updatedArchives)

                val updatedAll = _allPlans.value.filter { it.id != targetId }
                val activeId = _activePlannerId.value.takeIf { id -> updatedAll.any { it.id == id } }
                    ?: updatedAll.firstOrNull()?.id
                _allPlans.value = updatedAll
                _activePlannerId.value = activeId
                _activePlan.value = updatedAll.find { it.id == activeId }
                repository.savePlannerSelection(updatedAll, activeId)
                loadPlanExtras(activeId)
            }
        }
    }

    /**
     * Web: markPlannerPageRead — append the page, then union every item whose
     * full page range is now read (per-item completion, not all-or-nothing),
     * stamp the completion date when all items are done, recompute
     * completedDays from completed-items lengths.
     */
    fun recordPlannerResume(dayNumber: Int, page: Int) {
        val plan = _activePlan.value ?: return
        val assignment = plan.assignments.find { it.dayNumber == dayNumber } ?: return
        if (!PlannerEngine.canReadPage(plan, assignment, page)) return
        if (plan.lastReadPage != page) setLastReadPosition(page)
        viewModelScope.launch {
            val chapter = (_chapters.value.ifEmpty { repository.getChaptersFlow().firstOrNull().orEmpty() }).firstOrNull { page in it.pagesStart..it.pagesEnd } ?: return@launch
            repository.addRecentlyRead(chapter.id, chapter.nameSimple, pageNumber = page,
                plannerId = plan.id, plannerDay = dayNumber)
        }
    }

    fun restartActivePlan() {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val current = _activePlan.value ?: return@withLock
                if (current.assignments.any { !PlannerEngine.getAssignmentProgress(current, it).isComplete }) return@withLock
                val restarted = PlannerEngine.restartPlanner(current)
                val archives = (_archivedPlans.value.filterNot { it.id == current.id } +
                    current.copy(archivedAt = PlannerWire.isoFromEpochMs(System.currentTimeMillis())))
                repository.saveArchivedPlans(archives)
                _archivedPlans.value = archives
                val plans = _allPlans.value.filterNot { it.id == current.id } + restarted
                _allPlans.value = plans
                _activePlan.value = restarted
                _activePlannerId.value = restarted.id
                repository.savePlannerSelection(plans, restarted.id)
                loadPlanExtras(restarted.id)
            }
        }
    }

    /** Saves against the latest progress; the form's snapshot can never overwrite a reader update. */
    suspend fun recordOutsideReading(planId: String, first: Int, last: Int, date: String, timing: String,
        pageSeconds: Map<Int, Long>, requestId: String): OutsideReadingResult = plannerMutationMutex.withLock {
        val current = _activePlan.value?.takeIf { it.id == planId } ?: error("plan_changed")
        // A repeated request ID is a successful retry, never another analytics session.
        current.outsideReadings[requestId]?.let { existing ->
            val day = PlannerEngine.getResumeAssignment(current)
            return@withLock OutsideReadingResult(current, existing, day?.dayNumber,
                day?.let { PlannerEngine.getAssignmentReadingResumePage(current, it) })
        }
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val pace = PlannerOutsideReadings.pace((_allPlans.value + _archivedPlans.value).distinctBy { it.id }, _sessionTimersByPlan.value)
            PlannerOutsideReadings.record(current, first, last, date, timing, pageSeconds, pace, requestId)
        }
        val plans = _allPlans.value.map { if (it.id == planId) result.plan else it }
        repository.saveOutsidePlannerReading(plans, planId, result.entry)
        _allPlans.value = plans
        _activePlan.value = result.plan
        val page = result.resumePage ?: last
        val day = result.resumeDay ?: current.assignments.lastOrNull()?.dayNumber ?: 1
        // Same resume source as the in-app planner reader and home Continue card.
        val chapter = _chapters.value.firstOrNull { page in it.pagesStart..it.pagesEnd }
        if (chapter != null) try {
            repository.addRecentlyRead(chapter.id, chapter.nameSimple, pageNumber = page, plannerId = planId, plannerDay = day)
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { /* The durable planner remains the resume source. */ }
        result
    }

    fun markPageRead(dayNumber: Int, pageNumber: Int) = updateActivePlan {
        PlannerReadingProgress.markPageRead(it, dayNumber, pageNumber)
    }

    /** Complete and advance against one current snapshot, including rapid taps and remote changes. */
    suspend fun advancePlannerPage(planId: String, dayNumber: Int, page: Int): Pair<Int, Boolean>? = plannerMutationMutex.withLock {
        val current = _activePlan.value?.takeIf { it.id == planId } ?: return@withLock null
        val assignment = current.assignments.find { it.dayNumber == dayNumber } ?: return@withLock null
        if (!PlannerEngine.canReadPage(current, assignment, page)) return@withLock null
        val updated = PlannerReadingProgress.markPageRead(current, dayNumber, page)
        if (updated != current) persistActivePlan(updated)
        val complete = PlannerEngine.getAssignmentProgress(updated, assignment).isComplete
        val limit = PlannerEngine.getAssignmentReadingPageLimit(updated, assignment)
        val next = assignment.items.flatMap { (it.pageStart..it.pageEnd).toList() }
            .filter { it > page && it <= limit }.minOrNull() ?: limit
        next to complete
    }

    /**
     * Legacy count updates may undo progress, but cannot bulk-complete unread work.
     */
    fun setPlannerAssignmentProgress(dayNumber: Int, completedCount: Int) = updateActivePlan {
        val assignment = it.assignments.find { a -> a.dayNumber == dayNumber }
        if (assignment == null || completedCount > PlannerEngine.getAssignmentProgress(it, assignment).completedCount) it
        else PlannerReadingProgress.setItemCount(it, dayNumber, completedCount)
    }

    /**
     * Validate the actual prayer partition before applying a slot action.
     */
    fun setPrayerSlotCompleted(dayNumber: Int, slotStart: Int, slotEnd: Int, complete: Boolean) = updateActivePlan {
        val assignment = it.assignments.find { a -> a.dayNumber == dayNumber }
        val slot = PlannerEngine.buildPrayerSlots(it, assignment, null, activePrayers = _activePrayers.value)
            .find { s -> s.slotStart == slotStart && s.slotEnd == slotEnd }
        if (complete && slot?.status != "current") it
        else PlannerReadingProgress.setPrayerSlotCompleted(it, dayNumber, slotStart, slotEnd, complete)
    }

    fun markPlannerItemComplete(dayNumber: Int, rangeValue: String) = updateActivePlan {
        PlannerReadingProgress.completeItem(it, dayNumber, rangeValue)
    }

    fun toggleAssignmentCompleted(dayNumber: Int) = updateActivePlan { current ->
        val assignment = current.assignments.find { it.dayNumber == dayNumber }
        if (assignment == null || !PlannerEngine.getAssignmentProgress(current, assignment).isComplete) current
        else PlannerReadingProgress.setItemCount(current, dayNumber, 0)
    }

    /**
     * Normalize completed work only; finishing a day must never fill unread gaps.
     */
    fun markAssignmentCompleted(dayNumber: Int) = updateActivePlan { current ->
        val assignment = current.assignments.find { it.dayNumber == dayNumber }
        if (assignment == null || !PlannerEngine.getAssignmentProgress(current, assignment).isComplete) current
        else PlannerReadingProgress.setItemCount(current, dayNumber, assignment.items.size)
    }

    fun setLastReadPosition(pageNumber: Int, verseKey: String? = null) = updateActivePlan {
        val assignment = it.assignments.firstOrNull { a -> PlannerEngine.canReadPage(it, a, pageNumber) }
        if (assignment == null) it else it.copy(lastReadPage = pageNumber,
            lastReadVerseKey = verseKey ?: it.lastReadVerseKey.takeIf { _ -> it.lastReadPage == pageNumber })
    }

    fun rebalancePlan(strategy: String, customDurationDays: Int? = null) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val current = _activePlan.value ?: return@withLock
                val rebalanced = PlannerEngine.rebalancePlanner(current, strategy, customDurationDays)
                if (rebalanced != current) persistActivePlan(rebalanced)
            }
        }
    }

    /**
     * Web: adjustActivePlannerPace — thin wrapper over the custom_pace rebalance.
     * Web store :559 → adjustPlannerPace → rebalancePlanner('custom_pace', n).
     */
    fun adjustActivePlannerPace(newDurationDays: Int) {
        rebalancePlan("custom_pace", newDurationDays)
    }

    /** Creation guard: true when a plan with this title already exists (case-insensitive). */
    fun planTitleExists(title: String): Boolean {
        val needle = title.trim()
        if (needle.isEmpty()) return false
        return (_allPlans.value + _archivedPlans.value).any {
            it.title.trim().equals(needle, ignoreCase = true)
        }
    }

    fun restoreArchivedPlan(planId: String) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val target = _archivedPlans.value.find { it.id == planId } ?: return@withLock
                val updatedArchives = _archivedPlans.value.filter { it.id != planId }
                _archivedPlans.value = updatedArchives
                repository.saveArchivedPlans(updatedArchives)

                // Restoring drops the archive stamp: the plan is live again.
                persistActivePlan(target.copy(archivedAt = null))
            }
        }
    }

    fun deleteArchivedPlan(planId: String) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val updatedArchives = _archivedPlans.value.filter { it.id != planId }
                _archivedPlans.value = updatedArchives
                repository.saveArchivedPlans(updatedArchives)
            }
        }
    }

    /**
     * Reflections for [planId]: the planId-keyed store first (with createdAt),
     * the plan-embedded map as legacy fallback.
     */
    private fun reflectionEntriesFor(planId: String, plan: ReadingPlan?): Map<Int, PlannerReflection> =
        _reflectionEntriesByPlan.value[planId]
            ?: PlannerWire.reflectionsFromEmbedded(plan?.assignmentReflections)

    /**
     * Web: addPlannerReflection — active-plan overload (signature unchanged).
     * Writes the embedded map as before AND the planId-keyed plannerReflections
     * entry { text, createdAt } so reflections survive plan switches.
     */
    fun saveReflection(dayNumber: Int, note: String) {
        val planId = _activePlan.value?.id ?: return
        saveReflectionForPlan(planId, dayNumber, note)
    }

    /** Capture the plan identity and serialize both stores so completion/restart cannot lose a note. */
    fun saveReflectionForPlan(planId: String, dayNumber: Int, note: String) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                val plan = (_archivedPlans.value + _allPlans.value).find { it.id == planId } ?: return@withLock
                val entries = (PlannerWire.reflectionsFromEmbedded(plan.assignmentReflections) +
                    _reflectionEntriesByPlan.value[planId].orEmpty()).toMutableMap()
                val embedded = plan.assignmentReflections.toMutableMap()
                if (note.isNotBlank()) {
                    entries[dayNumber] = PlannerReflection(note, System.currentTimeMillis())
                    embedded[dayNumber] = note
                } else {
                    entries.remove(dayNumber); embedded.remove(dayNumber)
                }
                _reflectionEntriesByPlan.value = _reflectionEntriesByPlan.value + (planId to entries)
                val updated = plan.copy(assignmentReflections = embedded)
                if (_allPlans.value.any { it.id == planId }) {
                    _allPlans.value = _allPlans.value.map { if (it.id == planId) updated else it }
                    if (_activePlannerId.value == planId) _activePlan.value = updated
                }
                if (_archivedPlans.value.any { it.id == planId }) {
                    _archivedPlans.value = _archivedPlans.value.map { if (it.id == planId) updated else it }
                }
                repository.savePlannerJournal(_allPlans.value, _activePlannerId.value, _archivedPlans.value, planId, entries)
            }
        }
    }

    fun getReflectionForPlan(planId: String, dayNumber: Int): String {
        _reflectionEntriesByPlan.value[planId]?.get(dayNumber)?.let { return it.text }
        return (_allPlans.value + _archivedPlans.value).find { it.id == planId }
            ?.assignmentReflections?.get(dayNumber).orEmpty()
    }

    fun buildRevisionPlan() {
        val current = _activePlan.value ?: return
        val chaptersVal = _chapters.value
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                // Archive current plan first (web stamps archivedAt on the entry).
                val updatedArchives = _archivedPlans.value + current.copy(
                    archivedAt = PlannerWire.isoFromEpochMs(System.currentTimeMillis())
                )
                _archivedPlans.value = updatedArchives
                repository.saveArchivedPlans(updatedArchives)

                // Note: old buildRevisionPlan logic overwrote active plan. We should probably do similar but just create new one
                val revision = PlannerEngine.buildRevisionPlanner(current, chaptersVal)

                // We should delete current from all plans because we archived it
                val updatedAll = _allPlans.value.filter { it.id != current.id }

                val finalAll = updatedAll + revision
                _allPlans.value = finalAll
                _activePlannerId.value = revision.id
                _activePlan.value = revision
                repository.savePlannerSelection(finalAll, revision.id)
                loadPlanExtras(revision.id)
            }
        }
    }

    fun fetchPrayerTimings(lat: Double = 21.4225, lng: Double = 39.8262) { // Default Mecca coordinates
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val todayStr = PlannerEngine.formatPlannerDate()
            try {
                // Fetch from Aladhan API
                val url = "https://api.aladhan.com/v1/timings?latitude=$lat&longitude=$lng&method=2"
                val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                try {
                    if (connection.responseCode == 200) {
                        val stream = connection.inputStream.bufferedReader().use { it.readText() }
                        val json = org.json.JSONObject(stream)
                        if (json.optInt("code") == 200) {
                            val dataObj = json.getJSONObject("data")
                            val timingsObj = dataObj.getJSONObject("timings")
                            val timingsMap = mapOf(
                                "Fajr" to timingsObj.getString("Fajr"),
                                "Dhuhr" to timingsObj.getString("Dhuhr"),
                                "Asr" to timingsObj.getString("Asr"),
                                "Maghrib" to timingsObj.getString("Maghrib"),
                                "Isha" to timingsObj.getString("Isha")
                            )
                            _prayerTimings.value = PrayerTimings(date = todayStr, timings = timingsMap)
                            return@launch
                        }
                    }
                } finally { connection.disconnect() }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
            // Fallback default times
            _prayerTimings.value = PrayerTimings(
                date = todayStr,
                timings = mapOf(
                    "Fajr" to "05:00",
                    "Dhuhr" to "12:30",
                    "Asr" to "15:45",
                    "Maghrib" to "18:15",
                    "Isha" to "19:45"
                )
            )
        }
    }

    // ── Per-plan highlights (web: plannerBookmarks[plannerId]) ────────────
    // Writes go through the planId-keyed map; the active-plan view is re-derived
    // so existing collectors see the same values as before.
    fun togglePlannerBookmark(verseKey: String, surahName: String) {
        val planId = _activePlannerId.value ?: return
        togglePlannerBookmarkForPlan(planId, verseKey, surahName)
    }

    /**
     * Web parity: addPlannerBookmark(plannerId, verseKey, surahName, note) —
     * planId-keyed, deduped by verseKey, updates the note when it already exists.
     */
    fun addPlannerBookmark(planId: String, verseKey: String, surahName: String, note: String = "") =
        updatePlannerBookmarks(planId) { rows ->
            val existing = rows.indexOfFirst { it.verseKey == verseKey }
            if (existing < 0) rows + PlannerBookmark(verseKey, surahName, note)
            else if (note.isNotBlank()) rows.mapIndexed { i, row -> if (i == existing) row.copy(note = note) else row }
            else rows
        }

    fun togglePlannerBookmarkForPlan(planId: String, verseKey: String, surahName: String) =
        updatePlannerBookmarks(planId) { rows ->
            if (rows.any { it.verseKey == verseKey }) rows.filterNot { it.verseKey == verseKey }
            else rows + PlannerBookmark(verseKey, surahName)
        }

    fun removePlannerBookmark(verseKey: String) {
        val planId = _activePlannerId.value ?: return
        removePlannerBookmarkForPlan(planId, verseKey)
    }

    fun removePlannerBookmarkForPlan(planId: String, verseKey: String) =
        updatePlannerBookmarks(planId) { rows -> rows.filterNot { it.verseKey == verseKey } }

    private fun updatePlannerBookmarks(planId: String, change: (List<PlannerBookmark>) -> List<PlannerBookmark>) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            plannerMutationMutex.withLock {
                if ((_allPlans.value + _archivedPlans.value).none { it.id == planId }) return@withLock
                val before = _plannerBookmarksByPlan.value[planId] ?: repository.getPlannerBookmarks(planId)
                val bookmarks = change(before)
                _plannerBookmarksByPlan.value = _plannerBookmarksByPlan.value + (planId to bookmarks)
                if (planId == _activePlannerId.value) _plannerBookmarks.value = bookmarks
                repository.savePlannerBookmarks(planId, bookmarks)
            }
        }
    }

    // ── Reading timers (web: startPlannerTimer/stopPlannerTimer) ────────
    // Web keeps plannerSessionTimers[planId][day] = { totalSeconds, startedAt }.
    // Both live in the repository (key "planner_sessions_$planId") as the web
    // objects; startedAt is mirrored into [_timerStartedAtByPlan] so a running
    // timer survives plan switches.
    private val _timerStartedAt = MutableStateFlow<Map<Int, Long?>>(emptyMap())
    val timerStartedAt: StateFlow<Map<Int, Long?>> = _timerStartedAt.asStateFlow()

    /**
     * Web: startPlannerTimer — ensure a { startedAt, totalSeconds: 0 } entry
     * exists, then stamp startedAt. Mirrors the web guard `if (!timers[planId][day])`.
     */
    fun startPlannerTimer(planId: String? = null, dayNumber: Int) {
        val resolvedPlanId = planId ?: _activePlannerId.value ?: return
        val existing = (_sessionTimersByPlan.value[resolvedPlanId] ?: emptyMap())[dayNumber]
            ?: PlannerSessionTimer()
        val startedAt = System.currentTimeMillis()
        val updated = (_sessionTimersByPlan.value[resolvedPlanId] ?: emptyMap()).toMutableMap()
        updated[dayNumber] = existing.copy(startedAt = startedAt)
        _sessionTimersByPlan.value = _sessionTimersByPlan.value + (resolvedPlanId to updated)
        val started = (_timerStartedAtByPlan.value[resolvedPlanId] ?: emptyMap()).toMutableMap()
        started[dayNumber] = startedAt
        _timerStartedAtByPlan.value = _timerStartedAtByPlan.value + (resolvedPlanId to started)
        if (resolvedPlanId == _activePlannerId.value) {
            _sessionTotals.value = updated.mapValues { it.value.totalSeconds }
            _timerStartedAt.value = started
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try { repository.savePlannerSessionTimers(resolvedPlanId, updated) } catch (_: Exception) {}
        }
    }

    /** Persist additional seconds for a day (called periodically + on pause/exit). */
    fun stopPlannerTimer(dayNumber: Int, additionalSeconds: Long) {
        val planId = _activePlannerId.value ?: return
        stopPlannerTimerForPlan(planId, dayNumber, additionalSeconds)
    }

    /** Web parity: stopPlannerTimer(plannerId, dayNumber, additionalSeconds). */
    fun stopPlannerTimerForPlan(planId: String, dayNumber: Int, additionalSeconds: Long) {
        val started = (_timerStartedAtByPlan.value[planId] ?: emptyMap()).toMutableMap()
        if (started.remove(dayNumber) != null) {
            _timerStartedAtByPlan.value = _timerStartedAtByPlan.value + (planId to started)
            if (planId == _activePlannerId.value) _timerStartedAt.value = started
        }
        val updated = (_sessionTimersByPlan.value[planId] ?: emptyMap()).toMutableMap()
        val existing = updated[dayNumber] ?: PlannerSessionTimer()
        updated[dayNumber] = PlannerHistory.addReadingTime(existing, additionalSeconds)
        _sessionTimersByPlan.value = _sessionTimersByPlan.value + (planId to updated)
        if (planId == _activePlannerId.value) _sessionTotals.value = updated.mapValues { it.value.totalSeconds }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try { repository.savePlannerSessionTimers(planId, updated) } catch (_: Exception) {}
        }
    }
    private val _loggedSessionDeltas: MutableMap<String, MutableMap<Int, Long>> = mutableMapOf()

    /**
     * Bridges reading duration accumulated on a planner day into the global
     * "reading" session tracking via incremental deltas, preserving the day's
     * total duration display on both reader and dashboard.
     */
    fun logPlannerDayToSessions(dayNumber: Int, chapterId: Int? = null, plannerId: String? = null) {
        val planId = plannerId ?: _activePlannerId.value ?: return
        val total = (_sessionTimersByPlan.value[planId] ?: emptyMap())[dayNumber]?.totalSeconds ?: 0L
        if (total <= 0) return
        val planDeltas = _loggedSessionDeltas.getOrPut(planId) { mutableMapOf() }
        val alreadyLogged = planDeltas[dayNumber] ?: 0L
        val delta = total - alreadyLogged
        if (delta <= 0) return
        planDeltas[dayNumber] = total
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                repository.logReadingSession(delta.toInt(), "reading", chapterId)
            } catch (_: Exception) { /* planner time stays invisible rather than crash */ }
        }
    }

    // ── Prayer settings ─────────────────────────────────────────────────
    fun setActivePrayers(prayers: List<String>) {
        val cleaned = prayers.filter { PRAYER_NAMES.contains(it) }
            .sortedBy { PRAYER_NAMES.indexOf(it) }
            .takeIf { it.isNotEmpty() } ?: PRAYER_NAMES
        _activePrayers.value = cleaned
        plannerPrefs.edit().putStringSet("active_prayers", cleaned.toSet()).apply()
    }

    /** Web parity: prayerSettings.readPreference ('before' | 'after' | 'split', default 'after'). */
    fun setReadPreference(preference: String) {
        val cleaned = if (preference == "before" || preference == "after" || preference == "split") {
            preference
        } else {
            "after"
        }
        _readPreference.value = cleaned
        plannerPrefs.edit().putString("reading_preference", cleaned).apply()
    }

    /** Web parity: intentionPromptEnabled (default true). */
    fun setUseIntentionPrompt(enabled: Boolean) {
        _useIntentionPrompt.value = enabled
        plannerPrefs.edit().putBoolean("show_intention_prompt", enabled).apply()
    }

    fun setUseDeviceLocation(enabled: Boolean) {
        _useDeviceLocation.value = enabled
        plannerPrefs.edit().putBoolean("use_device_location", enabled).apply()
        if (enabled) {
            refreshPrayerTimingsWithDeviceLocation()
        } else {
            fetchPrayerTimings()
        }
    }

    /** Web parity: Aladhan timings for the device location (Mecca fallback). */
    fun refreshPrayerTimingsWithDeviceLocation() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val loc = getDeviceLocation()
            if (loc != null) {
                fetchPrayerTimings(loc.first, loc.second)
            } else {
                fetchPrayerTimings()
            }
        }
    }

    private fun getDeviceLocation(): Pair<Double, Double>? {
        return try {
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    appContext, android.Manifest.permission.ACCESS_COARSE_LOCATION
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return null
            val manager = appContext.getSystemService(android.content.Context.LOCATION_SERVICE)
                as? android.location.LocationManager ?: return null
            val providers = manager.getProviders(true)
            // Last-known first: instant, no GPS wait.
            for (name in listOf(
                android.location.LocationManager.NETWORK_PROVIDER,
                android.location.LocationManager.GPS_PROVIDER
            )) {
                if (!providers.contains(name)) continue
                try {
                    @Suppress("MissingPermission")
                    val last = manager.getLastKnownLocation(name)
                    if (last != null) return last.latitude to last.longitude
                } catch (_: Exception) {}
            }
            // Single fresh fix with a bounded wait (IO thread: blocking is fine).
            val latch = java.util.concurrent.CountDownLatch(1)
            var fresh: Pair<Double, Double>? = null
            val listener = object : android.location.LocationListener {
                override fun onLocationChanged(location: android.location.Location) {
                    fresh = location.latitude to location.longitude
                    latch.countDown()
                }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            }
            try {
                for (name in listOf(
                    android.location.LocationManager.NETWORK_PROVIDER,
                    android.location.LocationManager.GPS_PROVIDER
                )) {
                    if (!providers.contains(name)) continue
                    try {
                        @Suppress("MissingPermission")
                        manager.requestSingleUpdate(name, listener, null)
                        break
                    } catch (_: Exception) {}
                }
                latch.await(8, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                try { manager.removeUpdates(listener) } catch (_: Exception) {}
            }
            fresh
        } catch (_: Exception) {
            null
        }
    }
}
