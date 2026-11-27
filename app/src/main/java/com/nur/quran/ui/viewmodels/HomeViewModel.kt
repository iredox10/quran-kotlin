package com.nur.quran.ui.viewmodels

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nur.quran.data.db.entities.BookmarkEntity
import com.nur.quran.data.db.entities.ChapterEntity
import com.nur.quran.data.db.entities.CollectionEntity
import com.nur.quran.data.db.entities.ReadingSessionEntity
import com.nur.quran.data.db.entities.RecentlyReadEntity
import com.nur.quran.data.repository.QuranRepository
import com.nur.quran.utils.TourPrefs
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

sealed class HomeUiState {
    object Loading : HomeUiState()
    data class Success(val chapters: List<ChapterEntity>) : HomeUiState()
    data class Error(val message: String) : HomeUiState()
}

/** One column of the "This Week" heatmap, mirroring the web app's weekData entries. */
data class WeekDay(val label: String, val mins: Int, val isToday: Boolean, val seconds: Long = 0L)

/** Aggregated reading stats shown on Home, computed exactly like the web app. */
data class HomeStats(
    val streak: Int = 0,
    val todayMinutes: Int = 0,
    val totalHours: String = "0.0",
    val week: List<WeekDay> = emptyList(),
    val weekMax: Int = 1
)

/** One row of the onboarding checklist, mirroring the web app's ALL_TOURS. */
data class OnboardingTourRow(val id: String, val emoji: String, val label: String)

object OnboardingTours {
    const val HOME = "home-tour"
    const val HOME_ADVANCED = "home-tour-advanced"
    const val SURAH = "surah-tour"
    const val MEMORIZATION = "memorization-tour"
    const val PLANNER = "planner-tour"
    const val LIBRARY = "library-tour"

    val ROWS = listOf(
        OnboardingTourRow(HOME, "🏠", "Home Page"),
        OnboardingTourRow(SURAH, "📖", "Reading & Audio"),
        OnboardingTourRow(MEMORIZATION, "🧠", "Hifdh Mode"),
        OnboardingTourRow(PLANNER, "📅", "Study Planner"),
        OnboardingTourRow(LIBRARY, "📚", "Library")
    )

    /**
     * Every tour id the UI can show. The completed-tours flow seeds from ALL
     * persisted flags (TourPrefs.completedTourIds), so ids outside ROWS —
     * like HOME_ADVANCED — must be listed here for the integrity test and
     * future wiring.
     */
    val KNOWN_TOUR_IDS: Set<String> = (ROWS.map { it.id } + HOME_ADVANCED).toSet()
    val ROW_IDS: Set<String> = ROWS.map { it.id }.toSet()
}

/** Onboarding progress state for first-time mobile setup. */
data class OnboardingState(
    val completedTours: Set<String> = emptySet(),
    val totalSteps: Int = OnboardingTours.ROWS.size,
    val isDismissed: Boolean = false
) {
    val completedSteps: Int get() = completedTours.count { it in OnboardingTours.ROW_IDS }
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: QuranRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val tourPrefs = TourPrefs(context)

    // ─── Tour / coachmark / page-visit state (persisted, mirrors web store) ──

    private val _completedTours = MutableStateFlow(
        // Seed from EVERY persisted flag, not just ROWS: tour ids outside the
        // onboarding list (e.g. home-tour-advanced) otherwise resurrect on
        // every launch even after being completed.
        (OnboardingTours.KNOWN_TOUR_IDS + tourPrefs.completedTourIds())
            .filter(tourPrefs::isTourCompleted)
            .toSet()
    )
    val completedTours: StateFlow<Set<String>> = _completedTours.asStateFlow()

    private val _dismissedCoachmarks = MutableStateFlow<Set<String>>(emptySet())
    val dismissedCoachmarks: StateFlow<Set<String>> = _dismissedCoachmarks.asStateFlow()

    private val _homeVisits = MutableStateFlow(tourPrefs.pageVisits("home"))
    val homeVisits: StateFlow<Int> = _homeVisits.asStateFlow()

    private val _onboardingDismissed = MutableStateFlow(tourPrefs.isOnboardingDismissed())
    val onboardingState: StateFlow<OnboardingState> = combine(
        _completedTours,
        _onboardingDismissed
    ) { tours, dismissed ->
        OnboardingState(completedTours = tours, isDismissed = dismissed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), OnboardingState())

    fun recordHomeVisit() {
        tourPrefs.incrementPageVisit("home")
        _homeVisits.value = tourPrefs.pageVisits("home")
    }

    fun completeTour(id: String) {
        if (id !in _completedTours.value) {
            tourPrefs.completeTour(id)
            _completedTours.value = _completedTours.value + id
        }
    }

    fun dismissCoachmark(id: String) {
        if (id !in _dismissedCoachmarks.value) {
            tourPrefs.dismissCoachmark(id)
            _dismissedCoachmarks.value = _dismissedCoachmarks.value + id
        }
    }

    fun dismissOnboarding() {
        _onboardingDismissed.value = true
        tourPrefs.dismissOnboarding()
    }

    /** Clears all tour/coachmark flags so every tour can replay (profile "Replay All Tours"). */
    fun resetTours() {
        tourPrefs.resetTours()
        // Legacy surah/swipe-tip flags live in hifdh_settings (read by SurahScreen),
        // outside TourPrefs scope — clear here so callers need only this VM call.
        context.getSharedPreferences("hifdh_settings", Context.MODE_PRIVATE)
            .edit()
            .remove("has_seen_surah_tour")
            .remove("has_seen_swipe_tip")
            .apply()
        _completedTours.value = emptySet()
        _dismissedCoachmarks.value = emptySet()
    }

    private val _uiState = MutableStateFlow<HomeUiState>(HomeUiState.Loading)
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _browseMode = MutableStateFlow("surah") // "surah", "page", "juz", "hizb"
    val browseMode: StateFlow<String> = _browseMode.asStateFlow()

    val recentlyRead: StateFlow<List<RecentlyReadEntity>> = repository.getRecentlyReadFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Full history for the Recently Read screen (web /recent parity, 20 entries). */
    val recentlyReadHistory: StateFlow<List<RecentlyReadEntity>> = repository.getRecentlyReadHistoryFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun removeRecentlyRead(chapterId: Int) {
        viewModelScope.launch { repository.removeRecentlyRead(chapterId) }
    }

    fun clearRecentlyRead() {
        viewModelScope.launch { repository.clearRecentlyRead() }
    }

    val latestBookmark: StateFlow<BookmarkEntity?> = repository.getLatestBookmarkFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val readingSessions: StateFlow<List<ReadingSessionEntity>> = repository.getReadingSessionsFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Manual "Log activity" write path reusing the Room reading_sessions store. */
    fun logReadingSession(durationSeconds: Int, type: String = "reading", chapterId: Int? = null) {
        viewModelScope.launch {
            repository.logReadingSession(durationSeconds, type, chapterId)
        }
    }

    val bookmarks: StateFlow<List<BookmarkEntity>> = repository.getAllBookmarksFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val collections: StateFlow<List<CollectionEntity>> = repository.getCollectionsFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val currentDay = MutableStateFlow(LocalDate.now().toString())

    fun refreshIfDayChanged() {
        val today = LocalDate.now().toString()
        if (currentDay.value != today) {
            currentDay.value = today
        }
    }

    val stats: StateFlow<HomeStats> = combine(
        repository.getReadingSessionsFlow(),
        currentDay
    ) { sessions, _ ->
        HomeStatsCalculator.compute(sessions)
    }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeStats())

    private val _isOnline = MutableStateFlow(true)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { _isOnline.value = true }
        override fun onLost(network: Network) { _isOnline.value = isCurrentlyOnline() }
        override fun onUnavailable() { _isOnline.value = false }
    }

    init {
        _isOnline.value = isCurrentlyOnline()
        connectivityManager.registerDefaultNetworkCallback(networkCallback)
        // Offline-first warm: parse bundled JSONs + seed chapters in background
        // so the first surah open never pays parse/network cost.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try { repository.warmOfflineCaches() } catch (_: Exception) {}
        }
        viewModelScope.launch { repository.refreshReciters() }
        loadChapters()
    }

    override fun onCleared() {
        connectivityManager.unregisterNetworkCallback(networkCallback)
        super.onCleared()
    }

    private fun isCurrentlyOnline(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun loadChapters() {
        viewModelScope.launch {
            repository.getChaptersFlow()
                .catch { e ->
                    if (_uiState.value !is HomeUiState.Success) {
                        _uiState.value = HomeUiState.Error(e.message ?: "Unknown Error")
                    }
                }
                .collect { list ->
                    if (list.isEmpty()) {
                        refreshChapters()
                    } else {
                        _uiState.value = HomeUiState.Success(list)
                    }
                }
        }
    }

    fun refreshChapters() {
        viewModelScope.launch {
            if (_uiState.value !is HomeUiState.Success) {
                _uiState.value = HomeUiState.Loading
            }
            try {
                repository.refreshChapters()
            } catch (e: Exception) {
                if (_uiState.value !is HomeUiState.Success) {
                    _uiState.value = HomeUiState.Error(e.message ?: "Failed to refresh chapters")
                }
            }
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setBrowseMode(mode: String) {
        _browseMode.value = mode
    }

    // ─── Stats computation ──────────────────────────────────────────────
}

internal object HomeStatsCalculator {
    fun sessionLocalDateKey(
        session: ReadingSessionEntity,
        zone: ZoneId = ZoneId.systemDefault()
    ): String = if (session.timestamp > 0L) {
        Instant.ofEpochMilli(session.timestamp).atZone(zone).toLocalDate().toString()
    } else {
        session.date
    }

    private fun weekdayLabel(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
        DayOfWeek.SUNDAY -> "Sun"
        DayOfWeek.MONDAY -> "Mon"
        DayOfWeek.TUESDAY -> "Tue"
        DayOfWeek.WEDNESDAY -> "Wed"
        DayOfWeek.THURSDAY -> "Thu"
        DayOfWeek.FRIDAY -> "Fri"
        DayOfWeek.SATURDAY -> "Sat"
    }

    fun compute(
        sessions: List<ReadingSessionEntity>,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault()
    ): HomeStats {
        val secondsByDay = HashMap<String, Long>()
        var totalSeconds = 0L
        for (session in sessions) {
            val dayKey = sessionLocalDateKey(session, zone)
            secondsByDay[dayKey] = (secondsByDay[dayKey] ?: 0L) + session.duration
            totalSeconds += session.duration
        }

        val todayKey = today.toString()
        val todayMinutes = Math.round((secondsByDay[todayKey] ?: 0L) / 60.0f)
        val totalHours = String.format(java.util.Locale.US, "%.1f", totalSeconds / 3600.0)
        val streak = computeStreak(secondsByDay.keys, today)

        val week = (6 downTo 0).map { i ->
            val date = today.minusDays(i.toLong())
            val ds = date.toString()
            val daySeconds = secondsByDay[ds] ?: 0L
            val dayMins = Math.round(daySeconds / 60.0f)
            WeekDay(
                label = weekdayLabel(date.dayOfWeek),
                mins = dayMins,
                isToday = i == 0,
                seconds = daySeconds
            )
        }
        val weekMax = maxOf(week.maxOfOrNull { it.mins } ?: 0, 1)

        return HomeStats(
            streak = streak,
            todayMinutes = todayMinutes,
            totalHours = totalHours,
            week = week,
            weekMax = weekMax
        )
    }

    private fun computeStreak(uniqueDays: Set<String>, today: LocalDate): Int {
        if (uniqueDays.isEmpty()) return 0
        val todayStr = today.toString()
        val yesterdayStr = today.minusDays(1).toString()
        var cursor = when {
            todayStr in uniqueDays -> today
            yesterdayStr in uniqueDays -> today.minusDays(1)
            else -> return 0
        }
        var count = 0
        while (cursor.toString() in uniqueDays) {
            count++
            cursor = cursor.minusDays(1)
        }
        return count
    }
}
