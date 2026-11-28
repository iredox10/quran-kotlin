package com.nur.quran.ui.screens



import androidx.compose.ui.res.stringResource
import com.nur.quran.R

import android.content.Context
import androidx.compose.animation.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.nur.quran.data.JUZ_STARTS
import com.nur.quran.data.db.entities.ChapterEntity
import com.nur.quran.data.hifdh.HifdhQueueData
import com.nur.quran.data.hifdh.buildHifdhQueueData
import com.nur.quran.ui.components.HifdhBreakdownModal
import com.nur.quran.ui.components.HifdhGoalModal
import com.nur.quran.ui.components.HifdhTestModal
import com.nur.quran.ui.components.NurIcons
import com.nur.quran.ui.components.SettingsDrawer
import com.nur.quran.ui.viewmodels.HomeUiState
import com.nur.quran.ui.viewmodels.HomeViewModel
import com.nur.quran.ui.viewmodels.PackViewModel
import com.nur.quran.ui.viewmodels.SurahViewModel

private data class QueueData(
    val sabaqAll: List<String>,
    val sabaqDue: List<String>,
    val sabqiAll: List<String>,
    val sabqiDue: List<String>,
    val manzilAll: List<String>,
    val manzilDue: List<String>
)

private data class JuzProgress(
    val juzNum: Int,
    val totalAyahs: Int,
    val memAyahs: Int,
    val startChapterId: Int,
    val startAyah: Int,
    val pageNumber: Int
)

@Composable
fun MemorizeScreen(
    homeViewModel: HomeViewModel,
    surahViewModel: SurahViewModel,
    onSurahClick: (Int) -> Unit,
    onGoalResume: (chapterId: Int, verseKey: String?) -> Unit = { c, _ -> onSurahClick(c) },
    onBack: () -> Unit = {}
) {
    val homeState by homeViewModel.uiState.collectAsState()
    val memorizedAyahs by surahViewModel.memorizedAyahs.collectAsState()
    val hifdhHistory by surahViewModel.hifdhHistory.collectAsState()
    val hifdhEvents by surahViewModel.hifdhEvents.collectAsState()
    val evidence = remember(hifdhEvents) { hifdhEvents.groupBy { it.verseKey }.mapValues { com.nur.quran.data.hifdh.evidenceFor(it.value) } }
    val hifdhGoals by surahViewModel.hifdhGoals.collectAsState()
    val transitionLinks by surahViewModel.transitionLinks.collectAsState()
    val readingSessions by homeViewModel.readingSessions.collectAsState()
    val context = LocalContext.current

    var searchQuery by remember { mutableStateOf("") }
    var showMemorizedOnly by remember { mutableStateOf(false) }
    var viewMode by remember { mutableStateOf("surah") } // "surah" | "juz"
    var activeTestQueue by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    var showSettingsDrawer by remember { mutableStateOf(false) }
    var showWorkshop by remember { mutableStateOf(false) }
    var showGoalModal by remember { mutableStateOf(false) }
    var activeBreakdownModal by remember { mutableStateOf<Pair<String, List<Pair<String, String>>>?>(null) }

    val chapters = (homeState as? HomeUiState.Success)?.chapters ?: emptyList()

    val dueClock = com.nur.quran.ui.components.rememberHifdhClock()
    val queueData = remember(memorizedAyahs, hifdhHistory, evidence, dueClock) {
        val keys = memorizedAyahs.sortedWith(compareBy({ it.substringBefore(":").toIntOrNull() ?: 0 }, { it.substringAfter(":").toIntOrNull() ?: 0 }))
        val groups = keys.groupBy { key -> com.nur.quran.data.hifdh.classifyEvidenceQueue(
            evidence[key] ?: com.nur.quran.data.hifdh.HifdhEvidence(), hifdhHistory[key]?.card, dueClock) }
        fun all(queue: com.nur.quran.data.hifdh.HifdhQueue) = groups[queue].orEmpty()
        fun due(queue: com.nur.quran.data.hifdh.HifdhQueue) = all(queue).filter { com.nur.quran.data.hifdh.isHifdhDue(hifdhHistory[it]?.card, dueClock) }
        QueueData(all(com.nur.quran.data.hifdh.HifdhQueue.SABAQ), due(com.nur.quran.data.hifdh.HifdhQueue.SABAQ),
            all(com.nur.quran.data.hifdh.HifdhQueue.SABQI), due(com.nur.quran.data.hifdh.HifdhQueue.SABQI),
            all(com.nur.quran.data.hifdh.HifdhQueue.MANZIL), due(com.nur.quran.data.hifdh.HifdhQueue.MANZIL))
    }
    val totalDueToday = queueData.sabaqDue.size + queueData.sabqiDue.size + queueData.manzilDue.size

    val memorizedCounts = remember(memorizedAyahs) {
        memorizedAyahs.groupingBy { it.substringBefore(":").toIntOrNull() }.eachCount()
    }
    val memorizedSurahIds = remember(memorizedCounts, chapters) {
        chapters.filter { chapter ->
            (memorizedCounts[chapter.id] ?: 0) >= chapter.versesCount
        }.map { it.id to it.nameSimple }
    }

    val ayahRangeSections = remember(memorizedAyahs, chapters) {
        buildAyahRangeSections(memorizedAyahs, chapters)
    }

    val juzProgressList = remember(chapters, memorizedAyahs) {
        buildJuzRanges(chapters, memorizedAyahs)
    }

    Column(modifier = Modifier.fillMaxSize().background(hWhite)) {
        // Web Top Navbar
        TopNavbar(
            title = stringResource(R.string.app_name),
            subTitle = stringResource(R.string.ui_hifdh_73ef63),
            onThemeToggle = {
                isDarkThemeGlobal = !isDarkThemeGlobal
                context.getSharedPreferences("Settings", Context.MODE_PRIVATE)
                    .edit().putBoolean("is_dark_theme", isDarkThemeGlobal).apply()
            },
            onSettingsClick = { showSettingsDrawer = true },
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 20.dp)
        ) {
            item {
                Button(onClick = { showWorkshop = true }, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = hGold)) {
                    Icon(NurIcons.Brain, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.hifdh_start_today))
                }
            }
            // ── Header Title & Subtitle (Web MemorizeIndex.jsx) ──
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.ui_memorization_hub_5a5c7c),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = hInkMuted,
                        fontFamily = fontFamilyMono,
                        letterSpacing = 2.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.ui_hifdh_tracker_377987),
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = hInk,
                        fontFamily = fontFamilyUi
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    val recentlyRead by homeViewModel.recentlyRead.collectAsState()
                    val lastReadItem = recentlyRead.firstOrNull()

                    // Web MemorizeIndex.jsx: Continue = last memorizing session, else last read; hidden when neither.
                    val lastMemSession = readingSessions
                        .filter { it.type == "memorizing" && it.chapterId != null }
                        .maxByOrNull { it.timestamp }
                    val continueChapterId = lastMemSession?.chapterId ?: lastReadItem?.chapterId
                    val continueChapter = chapters.find { it.id == continueChapterId }
                    val continueName = continueChapter?.nameSimple ?: lastReadItem?.chapterName
                    val continueTimestamp = lastMemSession?.timestamp ?: lastReadItem?.timestamp
                    val continueTimeSince = continueTimestamp?.let { memorizeTimeSince(it, System.currentTimeMillis()) }.orEmpty()
                    // Resume deep-link: first unmemorized ayah (web ?verse= parity).
                    val continueResumeKey = if (continueChapterId != null && continueChapter != null) {
                        firstUnmemorizedAyah(memorizedAyahs, continueChapterId, continueChapter.versesCount)
                            ?.let { "$continueChapterId:$it" }
                    } else null

                    // Continue Last Session Banner Card (Web: only when a session/read exists)
                    if (continueChapterId != null && continueName != null) {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 460.dp)
                            .clickable { onGoalResume(continueChapterId, continueResumeKey) }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Brush.horizontalGradient(listOf(hTeal, hTealMid)))
                                .padding(18.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color.White.copy(alpha = 0.15f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(imageVector = NurIcons.BookOpen, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(stringResource(R.string.ui_continue_1_s_a3e532, continueName), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White, fontFamily = fontFamilyUi)
                                        Text(
                                            text = stringResource(R.string.ui_last_practiced_1_s_84f408, continueTimeSince),
                                            fontSize = 11.sp,
                                            color = Color.White.copy(alpha = 0.8f),
                                            fontFamily = fontFamilyMono
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.2f))
                                        .clickable { onGoalResume(continueChapterId, continueResumeKey) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(imageVector = NurIcons.PlayFilled, contentDescription = stringResource(R.string.ui_play_5d12bd), tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    } // hide Continue card when no session/read exists
                }
            }
            }

            // ── Top 3 Metric Cards Row (Surahs / Ayahs / Progress %) ──
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricStatCard(
                        countText = "${memorizedSurahIds.size}",
                        totalText = "/114",
                        label = stringResource(R.string.ui_surahs_70cfd2),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            activeBreakdownModal = "Memorized Surahs (${memorizedSurahIds.size})" to
                                memorizedSurahIds.map { (id, name) -> "$id. $name" to "Fully memorized ✓" }
                        }
                    )
                    MetricStatCard(
                        countText = "${memorizedAyahs.size}",
                        totalText = "/6236",
                        label = stringResource(R.string.ui_ayahs_978b6a),
                        modifier = Modifier.weight(1f),
                        onClick = { activeBreakdownModal = "Memorized Ayahs (${memorizedAyahs.size})" to ayahRangeSections }
                    )
                    MetricStatCard(
                        countText = "${if (memorizedAyahs.isNotEmpty()) Math.round((memorizedAyahs.size.toFloat() / 6236f) * 100) else 0}",
                        totalText = "%",
                        label = stringResource(R.string.ui_progress_1b9027),
                        modifier = Modifier.weight(1f),
                        onClick = {}
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))
            }

            // ── Two Large Quick Action Cards (Test My Hifdh + Set Goal) ──
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Test My Hifdh Card (Teal Gradient Background)
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = hTeal),
                        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(130.dp)
                            .clickable {
                                val queue = memorizedAyahs.sortedBy { key ->
                                    val p = key.split(":")
                                    (p.getOrNull(0)?.toIntOrNull() ?: 0) * 10000 + (p.getOrNull(1)?.toIntOrNull() ?: 0)
                                }
                                if (queue.isNotEmpty()) activeTestQueue = "All Memorized" to queue
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(imageVector = NurIcons.RefreshCw, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(stringResource(R.string.ui_test_my_hifdh_7302f5), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White, fontFamily = fontFamilyUi)
                            Text(stringResource(R.string.ui_review_mistakes_961ede), fontSize = 10.sp, color = Color.White.copy(alpha = 0.75f), fontFamily = fontFamilyMono)
                        }
                    }

                    // Set Goal Card (White Card with Gold Hover Accent)
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = hCream),
                        border = androidx.compose.foundation.BorderStroke(1.5.dp, hBoneDark),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(130.dp)
                            .clickable { showGoalModal = true }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(hBone),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(imageVector = NurIcons.Target, contentDescription = null, tint = hInkMid, modifier = Modifier.size(24.dp))
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(stringResource(R.string.ui_set_goal_3bd23e), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = hInk, fontFamily = fontFamilyUi)
                            Text(stringResource(R.string.ui_plan_memorization_2a56f3), fontSize = 10.sp, color = hInkMuted, fontFamily = fontFamilyMono)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }

            // ── 3 Revision Queue Cards (Sabaq, Sabqi, Manzil) matching Web colors ──
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.ui_revision_queues_c2832d), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = hInkMuted, fontFamily = fontFamilyMono, letterSpacing = 1.5.sp)
                    Text(
                        text = stringResource(R.string.ui_1_s_ayahs_due_today_99ffa4, totalDueToday),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (totalDueToday > 0) hGreen else hInkMuted,
                        fontFamily = fontFamilyMono
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RevisionQueueCard(
                        title = stringResource(R.string.ui_sabaq_new_e037d7),
                        totalCount = queueData.sabaqAll.size,
                        dueCount = queueData.sabaqDue.size,
                        bgColor = Color(0xFFF0FDF4),
                        borderColor = Color(0xFFBBF7D0),
                        textColor = Color(0xFF166534),
                        onClick = {
                            val queue = if (queueData.sabaqDue.isNotEmpty()) queueData.sabaqDue else queueData.sabaqAll
                            if (queue.isNotEmpty()) activeTestQueue = "Sabaq" to queue
                        }
                    )
                    RevisionQueueCard(
                        title = stringResource(R.string.ui_sabqi_recent_5663bb),
                        totalCount = queueData.sabqiAll.size,
                        dueCount = queueData.sabqiDue.size,
                        bgColor = Color(0xFFFEFCE8),
                        borderColor = Color(0xFFFEF08A),
                        textColor = Color(0xFF854D0E),
                        onClick = {
                            val queue = if (queueData.sabqiDue.isNotEmpty()) queueData.sabqiDue else queueData.sabqiAll
                            if (queue.isNotEmpty()) activeTestQueue = "Sabqi" to queue
                        }
                    )
                    RevisionQueueCard(
                        title = stringResource(R.string.ui_manzil_old_cbdb98),
                        totalCount = queueData.manzilAll.size,
                        dueCount = queueData.manzilDue.size,
                        bgColor = Color(0xFFF0F9FF),
                        borderColor = Color(0xFFBAE6FD),
                        textColor = Color(0xFF075985),
                        onClick = {
                            val queue = if (queueData.manzilDue.isNotEmpty()) queueData.manzilDue else queueData.manzilAll
                            if (queue.isNotEmpty()) activeTestQueue = "Manzil" to queue
                        }
                    )
                }

                Spacer(modifier = Modifier.height(28.dp))
            }

            // ── Active Goals Section ──
            if (hifdhGoals.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.ui_active_goals_983553),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = hInk,
                        fontFamily = fontFamilyUi,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        hifdhGoals.forEach { goal ->
                            val ch = chapters.find { it.id == goal.targetId }
                            val memCount = memorizedAyahs.count { it.startsWith("${goal.targetId}:") }
                            val totalVerses = ch?.versesCount ?: 1
                            val pct = Math.round((memCount.toFloat() / totalVerses) * 100)
                            val daysLeft = goal.daysLeft
                            val resumeAyah = firstUnmemorizedAyah(memorizedAyahs, goal.targetId, totalVerses)
                            val resumeKey = resumeAyah?.let { "${goal.targetId}:$it" }

                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(containerColor = hCream),
                                border = androidx.compose.foundation.BorderStroke(1.5.dp, hGold.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth().clickable { onGoalResume(goal.targetId, resumeKey) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 18.dp, top = 14.dp, bottom = 14.dp, end = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(text = stringResource(R.string.ui_memorize_1_s_15a72d, ch?.nameSimple ?: stringResource(R.string.ui_surah_a9f7c5)), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = hInk, fontFamily = fontFamilyUi)
                                        Text(
                                            text = if (daysLeft > 0) stringResource(R.string.ui_1_s_days_left_2_s_3_s_ayahs_5ca451, daysLeft, memCount, totalVerses)
                                            else if (pct >= 100) stringResource(R.string.ui_completed_1_s_2_s_ayahs_7d737e, memCount, totalVerses)
                                            else stringResource(R.string.ui_due_now_1_s_2_s_ayahs_b2e502, memCount, totalVerses),
                                            fontSize = 12.sp,
                                            color = if (daysLeft == 0L && pct < 100) Color(0xFFEF4444) else hInkMuted
                                        )
                                        if (resumeAyah != null) {
                                            Text(
                                                text = stringResource(R.string.ui_continue_from_ayah_1_s_6220b3, resumeAyah),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = hGold
                                            )
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(hGoldSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Canvas(modifier = Modifier.fillMaxSize().padding(3.dp)) {
                                            drawArc(
                                                color = hBoneDark,
                                                startAngle = -90f,
                                                sweepAngle = 360f,
                                                useCenter = false,
                                                style = Stroke(width = 3.dp.toPx())
                                            )
                                            drawArc(
                                                color = hGold,
                                                startAngle = -90f,
                                                sweepAngle = 360f * (pct / 100f),
                                                useCenter = false,
                                                style = Stroke(width = 3.dp.toPx())
                                            )
                                        }
                                        Text(text = stringResource(R.string.ui_1_s_fc9db1, pct), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = hInk, fontFamily = fontFamilyMono)
                                    }

                                    IconButton(
                                        onClick = { surahViewModel.deleteHifdhGoal(goal.id) },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(imageVector = NurIcons.X, contentDescription = stringResource(R.string.ui_delete_goal_8325db), tint = hInkMuted, modifier = Modifier.size(15.dp))
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))
                }
            }

            // ── View Mode Tabs & Search Filter ──
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(hBone)
                            .padding(3.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (viewMode == "surah") hWhite else Color.Transparent)
                                .clickable { viewMode = "surah" }
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Text(stringResource(R.string.ui_surahs_70cfd2), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (viewMode == "surah") hInk else hInkMuted)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (viewMode == "juz") hWhite else Color.Transparent)
                                .clickable { viewMode = "juz" }
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Text(stringResource(R.string.ui_ajzaa_juz_f68c53), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (viewMode == "juz") hInk else hInkMuted)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text(stringResource(R.string.ui_search_6d7a30), fontSize = 14.sp, color = hInkMuted) },
                        leadingIcon = { Icon(imageVector = NurIcons.Search, contentDescription = null, tint = hInkMuted, modifier = Modifier.size(18.dp)) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = hTeal,
                            unfocusedBorderColor = hBoneDark,
                            focusedContainerColor = hCream,
                            unfocusedContainerColor = hCream
                        ),
                        singleLine = true
                    )

                    Surface(
                        onClick = { showMemorizedOnly = !showMemorizedOnly },
                        shape = RoundedCornerShape(16.dp),
                        color = if (showMemorizedOnly) hGreen.copy(alpha = 0.15f) else hCream,
                        border = androidx.compose.foundation.BorderStroke(1.5.dp, if (showMemorizedOnly) hGreen else hBoneDark),
                        modifier = Modifier.height(52.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(imageVector = NurIcons.Award, contentDescription = null, tint = if (showMemorizedOnly) hGreen else hInkMid, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (showMemorizedOnly) stringResource(R.string.ui_memorized_only_c5d89b) else stringResource(R.string.ui_filter_memorized_458615),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (showMemorizedOnly) hGreen else hInkMid
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
            }

            // ── Surah or Juz Items Display ──
            if (viewMode == "surah") {
                val filteredChapters = chapters.filter { chapter ->
                    val matchesSearch = chapter.nameSimple.contains(searchQuery, ignoreCase = true) ||
                        chapter.translatedName.contains(searchQuery, ignoreCase = true) ||
                        chapter.id.toString() == searchQuery.trim()
                    if (showMemorizedOnly) {
                        val memCount = (memorizedCounts[chapter.id] ?: 0)
                        matchesSearch && memCount >= chapter.versesCount
                    } else matchesSearch
                }

                items(filteredChapters, key = { it.id }) { chapter ->
                    val memCount = (memorizedCounts[chapter.id] ?: 0)
                    val isMemorized = chapter.versesCount > 0 && memCount >= chapter.versesCount
                    val memPct = if (chapter.versesCount > 0) Math.round((memCount.toFloat() / chapter.versesCount) * 100) else 0

                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = hCream),
                        border = androidx.compose.foundation.BorderStroke(1.5.dp, if (isMemorized) hGreen else hBoneDark),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable { onSurahClick(chapter.id) }
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (isMemorized) hGreen.copy(alpha = 0.15f) else hBone),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = chapter.id.toString(),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isMemorized) hGreen else hInkMid,
                                            fontFamily = fontFamilyMono
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(text = chapter.nameSimple, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = hInk, fontFamily = fontFamilyUi)
                                            if (isMemorized) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Icon(imageVector = NurIcons.CheckCircle2, contentDescription = null, tint = hGreen, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(text = stringResource(R.string.ui_1_s_ayahs_be659c, chapter.versesCount), fontSize = 12.sp, color = hInkMuted)
                                            if (!isMemorized && memCount > 0) {
                                                Text(
                                                    text = stringResource(R.string.ui_1_s_done_6174e1, memCount),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = hGold,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(hGoldSoft)
                                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }

                                IconButton(
                                    onClick = { onSurahClick(chapter.id) },
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(hBone)
                                ) {
                                    Icon(imageVector = NurIcons.Play, contentDescription = stringResource(R.string.ui_play_5d12bd), tint = hInkMuted, modifier = Modifier.size(16.dp))
                                }
                            }

                            if (isMemorized || memCount > 0) {
                                Spacer(modifier = Modifier.height(10.dp))
                                LinearProgressIndicator(
                                    progress = (if (isMemorized) 100 else memPct).toFloat() / 100f,
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                    color = if (isMemorized) hGreen else hTeal,
                                    trackColor = hBone
                                )
                            }
                        }
                    }
                }
            } else {
                val q = searchQuery.trim().lowercase()
                val visibleJuzs = juzProgressList.filter { jp ->
                    val matchesSearch = q.isEmpty() ||
                        jp.juzNum.toString() == q ||
                        "juz ${jp.juzNum}".contains(q)
                    val matchesMem = if (showMemorizedOnly) jp.memAyahs >= jp.totalAyahs else true
                    matchesSearch && matchesMem
                }

                items(visibleJuzs, key = { it.juzNum }) { jp ->
                    val isMemorized = jp.memAyahs >= jp.totalAyahs
                    val memPct = if (jp.totalAyahs > 0) Math.round((jp.memAyahs.toFloat() / jp.totalAyahs) * 100) else 0

                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = hCream),
                        border = androidx.compose.foundation.BorderStroke(1.5.dp, if (isMemorized) hGreen else hBoneDark),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable { onSurahClick(jp.startChapterId) }
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (isMemorized) hGreen.copy(alpha = 0.15f) else hGoldSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = jp.juzNum.toString(),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isMemorized) hGreen else hGold,
                                            fontFamily = fontFamilyMono
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(text = stringResource(R.string.ui_juz_1_s_146e8b, jp.juzNum), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = hInk, fontFamily = fontFamilyUi)
                                            if (isMemorized) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Icon(imageVector = NurIcons.CheckCircle2, contentDescription = null, tint = hGreen, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        Text(text = stringResource(R.string.ui_starts_at_surah_1_s_2_s_page_3_s_971fa1, jp.startChapterId, jp.startAyah, jp.pageNumber), fontSize = 12.sp, color = hInkMuted)
                                    }
                                }

                                Icon(imageVector = NurIcons.ArrowRight, contentDescription = null, tint = hInkMuted, modifier = Modifier.size(16.dp))
                            }

                            if (jp.memAyahs > 0 || isMemorized) {
                                Spacer(modifier = Modifier.height(10.dp))
                                LinearProgressIndicator(
                                    progress = memPct.toFloat() / 100f,
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                    color = if (isMemorized) hGreen else hTeal,
                                    trackColor = hBone
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = stringResource(R.string.ui_1_s_2_s_ayahs_3_s_6526a3, jp.memAyahs, jp.totalAyahs, memPct),
                                    fontSize = 11.sp,
                                    color = hInkMuted,
                                    fontFamily = fontFamilyMono
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(96.dp)) }
        }
    }

    // Modal Overlays
    if (showGoalModal) {
        HifdhGoalModal(
            chapters = chapters,
            onDismiss = { showGoalModal = false },
            onAddGoal = { chapterId, targetDateMillis ->
                surahViewModel.addHifdhGoal(chapterId, targetDateMillis)
            }
        )
    }

    activeBreakdownModal?.let { (modalTitle, modalSections) ->
        HifdhBreakdownModal(
            title = modalTitle,
            sections = modalSections,
            onDismiss = { activeBreakdownModal = null }
        )
    }

    if (showWorkshop) com.nur.quran.ui.components.HifdhWorkshop(surahViewModel, chapters) { showWorkshop = false }

    activeTestQueue?.let { (queueName, queueItems) ->
        HifdhTestModal(
            testQueue = queueItems,
            queueType = queueName,
            chapters = chapters,
            onDismiss = { activeTestQueue = null },
            onLogReview = { verseKey, rating -> surahViewModel.logHifdhReview(verseKey, rating) },
            loadVerses = { keys -> surahViewModel.getVerseTexts(keys) },
            weakTransitions = transitionLinks,
            onAssessment = { key, result -> surahViewModel.logHifdhAssessment(key, result) }
        )
    }

    if (showSettingsDrawer) {
        val packVm: PackViewModel = hiltViewModel()
        val tafsirPackRows by packVm.tafsirPacks.collectAsState()
        val wordCached by packVm.wordCachedCount.collectAsState()
        val wordDownloading by packVm.wordIsDownloading.collectAsState()
        val wordProgress by packVm.wordProgressByTafsir.collectAsState()
                val syncState by packVm.syncUiState.collectAsState()
        SettingsDrawer(
            viewModel = surahViewModel,
            onDismiss = { showSettingsDrawer = false },
            tafsirPacks = tafsirPackRows,
            onDownloadTafsir = packVm::downloadTafsirPack,
            onCancelTafsir = packVm::cancelTafsirPack,
            onDeleteTafsir = packVm::deleteTafsirPack,
                    translationPacks = packVm.translationPacks.collectAsState().value, onDownloadTranslation = packVm::downloadTranslationPack, onCancelTranslation = packVm::cancelTranslationPack, onDeleteTranslation = packVm::deleteTranslationPack,
            wordCachedCount = wordCached,
            wordIsDownloading = wordDownloading,
            onDownloadAllWords = packVm::downloadAllMissingWordPacks,
                    onCancelAllWords = packVm::cancelAllWordPacks,
                    completedEvents = packVm.completedEvents,
                    syncState = syncState, onBackup = packVm::backupNow, onRestore = packVm::restoreNow,
            wordProgressByTafsir = wordProgress
        )
    }
}

/** Web MemorizeIndex.jsx timeSince: mins<60 → "Xm ago", hrs<24 → "Xh ago", else "Xd ago". */
internal fun memorizeTimeSince(sessionTimestamp: Long, now: Long = System.currentTimeMillis()): String {
    val mins = ((now - sessionTimestamp) / 60000).coerceAtLeast(0)
    if (mins < 60) return "${mins}m ago"
    val hrs = mins / 60
    if (hrs < 24) return "${hrs}h ago"
    return "${hrs / 24}d ago"
}

/** Web getResumeVerseKey: first ayah number in chapter not yet memorized, else null. */
private fun firstUnmemorizedAyah(memorizedAyahs: Set<String>, chapterId: Int, versesCount: Int): Int? {
    for (a in 1..versesCount) if (!memorizedAyahs.contains("$chapterId:$a")) return a
    return null
}

/** Shared pure rules in data/hifdh/HifdhQueues.kt (web MemorizeIndex.jsx parity). */
private fun buildQueueData(
    memorizedAyahs: Set<String>,
    hifdhHistory: Map<String, com.nur.quran.data.hifdh.HifdhHistoryEntry>,
    lastMemChapterId: Int?,
    now: Long
): QueueData {
    val q: HifdhQueueData = buildHifdhQueueData(memorizedAyahs, hifdhHistory, lastMemChapterId, now)
    return QueueData(
        sabaqAll = q.sabaqAll, sabaqDue = q.sabaqDue,
        sabqiAll = q.sabqiAll, sabqiDue = q.sabqiDue,
        manzilAll = q.manzilAll, manzilDue = q.manzilDue
    )
}

/** Web: juz progress derived from JUZ_STARTS boundaries + chapter verse counts. */
private fun buildJuzRanges(chapters: List<ChapterEntity>, memorizedAyahs: Set<String>): List<JuzProgress> {
    val verseCounts = chapters.associate { it.id to it.versesCount }
    return JUZ_STARTS.mapIndexed { index, start ->
        val sc = start.verseKey.substringBefore(":").toInt()
        val sa = start.verseKey.substringAfter(":").toInt()
        val next = JUZ_STARTS.getOrNull(index + 1)
        val ec: Int
        val ea: Int
        if (next == null) {
            ec = 114
            ea = verseCounts[114] ?: 6
        } else {
            ec = next.verseKey.substringBefore(":").toInt()
            ea = next.verseKey.substringAfter(":").toInt() - 1
        }
        var total = 0
        var mem = 0
        for (c in sc..ec) {
            val vc = verseCounts[c] ?: continue
            val first = if (c == sc) sa else 1
            val last = if (c == ec) ea.coerceAtLeast(0) else vc
            if (last < first) continue
            total += last - first + 1
            mem += memorizedAyahs.count { key ->
                val parts = key.split(":")
                parts.size == 2 &&
                    parts[0].toIntOrNull() == c &&
                    (parts[1].toIntOrNull() ?: 0) in first..last
            }
        }
        JuzProgress(index + 1, total, mem, sc, sa, start.pageNumber)
    }
}

/** Web: memorized ayahs grouped per surah with verse ranges like "1-3, 5". */
private fun buildAyahRangeSections(memorizedAyahs: Set<String>, chapters: List<ChapterEntity>): List<Pair<String, String>> {
    val grouped = memorizedAyahs.groupBy { it.substringBefore(":") }
    return grouped.toSortedMap(compareBy { it.toIntOrNull() ?: 0 }).mapNotNull { (cid, keys) ->
        val chapter = chapters.find { it.id == cid.toIntOrNull() } ?: return@mapNotNull null
        val nums = keys.mapNotNull { it.substringAfter(":").toIntOrNull() }.sorted()
        if (nums.isEmpty()) return@mapNotNull null
        val collapsed = collapseAyahRanges(nums)
        "${chapter.id}. ${chapter.nameSimple}" to "Verses: $collapsed • ${nums.size} ayahs"
    }
}

@Composable
private fun MetricStatCard(
    countText: String,
    totalText: String,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = hCream),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, hBoneDark),
        modifier = modifier.clickable { onClick() }
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(text = countText, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = hInk, fontFamily = fontFamilyUi)
                Text(text = totalText, fontSize = 12.sp, color = hInkMuted, modifier = Modifier.padding(bottom = 2.dp))
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = hInkMuted, fontFamily = fontFamilyMono, letterSpacing = 1.sp)
        }
    }
}

@Composable
private fun RevisionQueueCard(
    title: String,
    totalCount: Int,
    dueCount: Int,
    bgColor: Color,
    borderColor: Color,
    textColor: Color,
    onClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, borderColor),
        modifier = Modifier
            .width(150.dp)
            .clickable { onClick() }
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = textColor, fontFamily = fontFamilyUi)
                Text(text = stringResource(R.string.ui_1_s_c79f71, dueCount), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = textColor, fontFamily = fontFamilyMono)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = stringResource(R.string.ui_1_s_total_270c97, totalCount), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = textColor.copy(alpha = 0.7f), fontFamily = fontFamilyMono)
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth().height(32.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(text = stringResource(R.string.ui_review_due_b4ee46), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = textColor)
                }
            }
        }
    }
}
