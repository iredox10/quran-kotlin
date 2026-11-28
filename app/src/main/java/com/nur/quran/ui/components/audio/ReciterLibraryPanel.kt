package com.nur.quran.ui.components.audio


import androidx.compose.ui.res.stringResource
import com.nur.quran.R

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.nur.quran.data.audio.NetworkPolicy
import com.nur.quran.data.audio.Reciter
import com.nur.quran.data.audio.Reciters
import com.nur.quran.ui.components.NurIcons
import com.nur.quran.ui.screens.fontFamilyBody
import com.nur.quran.ui.screens.fontFamilyMono
import com.nur.quran.ui.screens.fontFamilyUi
import com.nur.quran.ui.screens.hBorderColor
import com.nur.quran.ui.screens.hCream
import com.nur.quran.ui.screens.hGold
import com.nur.quran.ui.screens.hGoldSoft
import com.nur.quran.ui.screens.hGreen
import com.nur.quran.ui.screens.hInk
import com.nur.quran.ui.screens.hInkMid
import com.nur.quran.ui.screens.hInkMuted
import com.nur.quran.ui.screens.hRed
import com.nur.quran.ui.screens.hSurface
import com.nur.quran.ui.viewmodels.AudioPacksViewModel

private val StyleOrder = listOf(
    Reciters.STYLE_MURATTAL,
    Reciters.STYLE_MUJAWWAD,
    Reciters.STYLE_MUALLIM,
)

/**
 * Full reciter library: search + style-grouped list with voice preview,
 * per-surah / full-mushaf offline downloads and delete-all.
 *
 * Fills its parent (intended as a drawer subview). Selection is hoisted via
 * [selectedReciterId]/[onSelectReciter]; download state comes from
 * [AudioPacksViewModel]. Never throws — preview playback is `runCatching`-
 * guarded and released via [DisposableEffect].
 */
@Composable
fun ReciterLibraryPanel(
    selectedReciterId: Int,
    onSelectReciter: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val packVm: AudioPacksViewModel = hiltViewModel()
    val context = LocalContext.current
    val wifiOnly by packVm.wifiOnly.collectAsState()
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        pendingAction?.invoke()
        pendingAction = null
    }
    fun runWithNotifPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingAction = action
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            action()
        }
    }

    val reciterStates by packVm.reciterStates.collectAsState()
    val downloadState by packVm.downloadState.collectAsState()
    val enqueuedKeys by packVm.enqueuedKeys.collectAsState()
    val stateByReciter = remember(reciterStates) {
        runCatching { reciterStates.associateBy { it.reciterId } }.getOrDefault(emptyMap())
    }

    // ── Shared 1:1 sample preview player (AudioSetupSheet pattern) ──
    var previewPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var previewPlayingId by remember { mutableIntStateOf(-1) }
    var previewLoadingId by remember { mutableIntStateOf(-1) }

    fun stopPreview() {
        runCatching {
            previewPlayer?.setOnPreparedListener(null)
            previewPlayer?.setOnCompletionListener(null)
            previewPlayer?.setOnErrorListener(null)
            runCatching { previewPlayer?.stop() }
            previewPlayer?.release()
        }
        previewPlayer = null
        previewPlayingId = -1
        previewLoadingId = -1
    }

    fun startPreview(targetId: Int) {
        // Toggle off when tapping the reciter already previewing/loading.
        if (previewPlayingId == targetId || previewLoadingId == targetId) {
            stopPreview()
            return
        }
        val url = runCatching { Reciters.buildAudioUrl(targetId, "1:1") }.getOrNull() ?: return
        stopPreview()
        previewLoadingId = targetId
        runCatching {
            val player = MediaPlayer()
            previewPlayer = player
            player.setDataSource(url)
            player.setOnPreparedListener {
                if (previewLoadingId == targetId) {
                    previewLoadingId = -1
                    previewPlayingId = targetId
                    runCatching { it.start() }
                } else {
                    runCatching { it.release() }
                }
            }
            player.setOnCompletionListener { stopPreview() }
            player.setOnErrorListener { _, _, _ ->
                stopPreview()
                true
            }
            player.prepareAsync()
        }.onFailure { stopPreview() }
    }

    // Reciter id whose surah list is open (per-qari download screen), else null.
    var surahListFor by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(Unit) {
        onDispose { stopPreview() }
    }

    val openSurahs = surahListFor
    if (openSurahs != null) {
        ReciterSurahsView(
            reciterId = openSurahs,
            onBack = { surahListFor = null },
            onSelectReciter = onSelectReciter,
        )
        return
    }

    var searchQuery by remember { mutableStateOf("") }
    val filtered = remember(searchQuery, Reciters.ALL) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) Reciters.ALL
        else Reciters.ALL.filter {
            it.name.lowercase().contains(q) || it.style.lowercase().contains(q)
        }
    }
    val grouped = remember(filtered) {
        runCatching { filtered.groupBy { it.style } }.getOrDefault(emptyMap())
    }
    val orderedStyles = remember(grouped) {
        StyleOrder.filter { grouped.containsKey(it) } +
            (grouped.keys - StyleOrder.toSet()).sorted()
    }
    val unmetered = remember(downloadState, enqueuedKeys, wifiOnly) {
        runCatching { NetworkPolicy.isUnmetered(context) }.getOrDefault(true)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text(
                    text = stringResource(R.string.ui_search_reciters_004d31),
                    color = hInkMuted,
                    fontFamily = fontFamilyBody,
                    fontSize = 14.sp,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = NurIcons.Search,
                    contentDescription = null,
                    tint = hInkMuted,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = NurIcons.X,
                            contentDescription = stringResource(R.string.ui_clear_search_87e328),
                            tint = hInkMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
        )

        // Download network policy toggle (Wi-Fi only vs. mobile data)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(hSurface)
                .clickable { packVm.setWifiOnly(!wifiOnly) }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "Wi-Fi only downloads",
                    fontFamily = fontFamilyUi,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    color = hInk,
                )
                Text(
                    text = if (wifiOnly) "Pause downloads on mobile data" else "Download on Wi-Fi or mobile data",
                    fontFamily = fontFamilyBody,
                    fontSize = 11.sp,
                    color = hInkMuted,
                )
            }
            androidx.compose.material3.Switch(
                checked = wifiOnly,
                onCheckedChange = { packVm.setWifiOnly(it) },
            )
        }

        if (wifiOnly && !unmetered && enqueuedKeys.isNotEmpty()) {
            Text(
                text = stringResource(R.string.ui_waiting_for_wifi_downloads_resume_automatically_ffd4a7),
                fontFamily = fontFamilyBody,
                fontSize = 11.sp,
                color = hGold,
            )
        }

        // Plain Column (not LazyColumn): the drawer subview host is itself a
        // vertically scrollable Column, in which a LazyColumn collapses to
        // zero height. 20 reciters render fine without virtualization.
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            orderedStyles.forEach { style ->
                Text(
                    text = style.uppercase(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = hInkMuted,
                    letterSpacing = 1.sp,
                    fontFamily = fontFamilyMono,
                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                )
                (grouped[style].orEmpty()).forEach { reciter ->
                    val dl = stateByReciter[reciter.id]
                    val downloaded = dl?.downloadedSurahs ?: 0
                    val fullyOffline = downloaded >= 114
                    val activeProgress = remember(downloadState, reciter.id) {
                        runCatching {
                            downloadState
                                .filter { (key, p) ->
                                    p.isDownloading && key.startsWith("${reciter.id}:")
                                }
                                .mapNotNull { (key, p) ->
                                    val chapter = key.substringAfter(":").toIntOrNull()
                                        ?: return@mapNotNull null
                                    chapter to p
                                }
                                .sortedBy { it.first }
                        }.getOrDefault(emptyList())
                    }
                    val hasQueued = remember(enqueuedKeys, reciter.id) {
                        enqueuedKeys.any { it.startsWith("${reciter.id}:") }
                    }
                    ReciterLibraryRow(
                        reciter = reciter,
                        selected = reciter.id == selectedReciterId,
                        fullyOffline = fullyOffline,
                        downloadedSurahs = downloaded,
                        activeProgress = activeProgress,
                        isDownloadingOrQueued = activeProgress.isNotEmpty() || dl?.isBusy == true || hasQueued,
                        previewPlaying = previewPlayingId == reciter.id,
                        previewLoading = previewLoadingId == reciter.id,
                        hasPreview = runCatching {
                            Reciters.buildAudioUrl(reciter.id, "1:1") != null
                        }.getOrDefault(false),
                        onSelect = { onSelectReciter(reciter.id) },
                        onPreview = { startPreview(reciter.id) },
                        onSurahDownload = { surahListFor = reciter.id },
                        onDownloadAll = { runWithNotifPermission { packVm.downloadMushaf(reciter.id, wifiOnly) } },
                        onCancelAll = { packVm.cancelMushaf(reciter.id) },
                        onDeleteAll = { packVm.deleteReciter(reciter.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReciterLibraryRow(
    reciter: Reciter,
    selected: Boolean,
    fullyOffline: Boolean,
    downloadedSurahs: Int,
    activeProgress: List<Pair<Int, com.nur.quran.data.audio.DownloadProgress>>,
    isDownloadingOrQueued: Boolean,
    previewPlaying: Boolean,
    previewLoading: Boolean,
    hasPreview: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
    onSurahDownload: () -> Unit,
    onDownloadAll: () -> Unit,
    onCancelAll: () -> Unit,
    onDeleteAll: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) hCream else hSurface)
            .clickable(onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = reciter.name,
                        fontFamily = fontFamilyUi,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 14.sp,
                        color = hInk,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (selected) {
                        Icon(
                            imageVector = NurIcons.Check,
                            contentDescription = stringResource(R.string.ui_selected_reciter_9f6719),
                            tint = hGold,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = reciter.style,
                        fontFamily = fontFamilyMono,
                        fontSize = 11.sp,
                        color = hInkMuted,
                    )
                    Text(
                        text = stringResource(R.string.ui_1_s_114_bba161, downloadedSurahs),
                        fontFamily = fontFamilyMono,
                        fontSize = 11.sp,
                        color = hInkMuted,
                    )
                    if (fullyOffline) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(hGreen.copy(alpha = 0.15f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                imageVector = NurIcons.CheckCircle2,
                                contentDescription = null,
                                tint = hGreen,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = stringResource(R.string.ui_offline_c68993),
                                fontFamily = fontFamilyMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                letterSpacing = 0.5.sp,
                                color = hGreen,
                            )
                        }
                    }
                }
            }
            if (hasPreview) {
                when {
                    previewLoading -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = hGold,
                        )
                    }
                    previewPlaying -> {
                        IconButton(onClick = onPreview, modifier = Modifier.size(36.dp)) {
                            Icon(
                                imageVector = NurIcons.PauseFilled,
                                contentDescription = stringResource(R.string.ui_stop_preview_598779),
                                tint = hGold,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    else -> {
                        IconButton(onClick = onPreview, modifier = Modifier.size(36.dp)) {
                            Icon(
                                imageVector = NurIcons.Play,
                                contentDescription = stringResource(R.string.ui_preview_1_s_af4d2b, reciter.name),
                                tint = hInkMid,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        // Live per-surah progress lines ("reciter:chapter" keys).
        activeProgress.forEach { (chapter, p) ->
            Text(
                text = if (p.total > 0) stringResource(R.string.ui_surah_1_s_2_s_3_s_0ce9fc, chapter, p.downloaded, p.total)
                else stringResource(R.string.ui_surah_1_s_starting_4210ee, chapter),
                fontFamily = fontFamilyMono,
                fontSize = 11.sp,
                color = hGold,
            )
        }
        if (!fullyOffline && activeProgress.isEmpty() && downloadedSurahs > 0) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(hBorderColor.copy(alpha = 0.5f))
                    .padding(vertical = 2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(downloadedSurahs / 114f)
                        .clip(RoundedCornerShape(4.dp))
                        .background(hGold)
                        .padding(vertical = 2.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasPreview) {
                TextButton(onClick = onSurahDownload) {
                    Icon(
                        imageVector = NurIcons.Download,
                        contentDescription = null,
                        tint = hGold,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.ui_surah_60fea6),
                        color = hGold,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        fontFamily = fontFamilyUi,
                    )
                }
                if (!fullyOffline && !isDownloadingOrQueued) {
                    TextButton(onClick = onDownloadAll) {
                        Icon(
                            imageVector = NurIcons.Download,
                            contentDescription = null,
                            tint = hGold,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(R.string.ui_all_85f3b4),
                            color = hGold,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            fontFamily = fontFamilyUi,
                        )
                    }
                }
            }
            if (isDownloadingOrQueued) {
                TextButton(onClick = onCancelAll) {
                    Text(
                        text = stringResource(R.string.ui_cancel_77dfd2),
                        color = hRed,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        fontFamily = fontFamilyUi,
                    )
                }
            }
            if (downloadedSurahs > 0) {
                TextButton(onClick = onDeleteAll) {
                    Text(
                        text = stringResource(R.string.ui_delete_all_081705),
                        color = hRed,
                        fontSize = 13.sp,
                        fontFamily = fontFamilyUi,
                    )
                }
            }
        }
    }
}

/**
 * Per-qari surah list: every surah by NAME (never bare numbers) with
 * single-surah download and a Download-all header. Opened from a reciter
 * row's Surah action; back returns to the library.
 */
@Composable
private fun ReciterSurahsView(
    reciterId: Int,
    onBack: () -> Unit,
    onSelectReciter: (Int) -> Unit,
) {
    val packVm: AudioPacksViewModel = hiltViewModel()
    val context = LocalContext.current
    val wifiOnly by packVm.wifiOnly.collectAsState()
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        pendingAction?.invoke()
        pendingAction = null
    }
    fun runWithNotifPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingAction = action
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            action()
        }
    }
    val chapters by packVm.chapters.collectAsState()
    val reciterStates by packVm.reciterStates.collectAsState()
    val downloadState by packVm.downloadState.collectAsState()
    val enqueuedKeys by packVm.enqueuedKeys.collectAsState()
    // Re-evaluated on every state change so the waiting reason stays fresh.
    val unmetered = remember(downloadState, enqueuedKeys) {
        runCatching { NetworkPolicy.isUnmetered(context) }.getOrDefault(true)
    }
    val waitingForWifi = wifiOnly && !unmetered

    var query by remember { mutableStateOf("") }
    val filtered = remember(query, chapters) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) chapters
        else chapters.filter {
            it.nameSimple.lowercase().contains(q) ||
                it.nameArabic.contains(query.trim()) ||
                it.id.toString() == q
        }
    }
    val downloadedCount = remember(downloadState, reciterStates, chapters, reciterId) {
        chapters.count { runCatching { packVm.isSurahDownloaded(reciterId, it.id) }.getOrDefault(false) }
    }
    val busy = remember(downloadState, reciterId) {
        downloadState.any { (key, p) -> p.isDownloading && key.startsWith("$reciterId:") }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                Icon(imageVector = NurIcons.ChevronLeft, contentDescription = stringResource(R.string.ui_back_to_reciters_b42423), tint = hInk, modifier = Modifier.size(20.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = runCatching { Reciters.nameOf(reciterId) }.getOrDefault("Reciter $reciterId"),
                    fontFamily = fontFamilyUi,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = hInk,
                )
                Text(
                    text = stringResource(R.string.ui_1_s_2_s_surahs_offline_4f7dd3, downloadedCount, chapters.size.coerceAtLeast(114)),
                    fontFamily = fontFamilyMono,
                    fontSize = 11.sp,
                    color = hInkMuted,
                )
            }
            TextButton(onClick = { onSelectReciter(reciterId) }) {
                Text(stringResource(R.string.ui_select_859822), color = hGold, fontWeight = FontWeight.Bold, fontSize = 13.sp, fontFamily = fontFamilyUi)
            }
        }

        Button(
            onClick = { runWithNotifPermission { runCatching { packVm.downloadMushaf(reciterId, wifiOnly) } } },
            colors = ButtonDefaults.buttonColors(containerColor = hGold),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
        ) {
            Icon(imageVector = NurIcons.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.ui_download_all_surahs_83fe6c), color = Color.White, fontWeight = FontWeight.Bold, fontFamily = fontFamilyUi, fontSize = 14.sp)
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(text = stringResource(R.string.ui_search_surahs_6e3b9b), color = hInkMuted, fontFamily = fontFamilyBody, fontSize = 14.sp) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
        )

        if (busy) {
            Text(
                text = stringResource(R.string.ui_downloading_c177e4),
                fontFamily = fontFamilyMono,
                fontSize = 11.sp,
                color = hGold,
            )
        }
        val anyQueued = remember(enqueuedKeys, reciterId) { enqueuedKeys.any { it.startsWith("$reciterId:") } }
        if (!busy && anyQueued && waitingForWifi) {
            Text(
                text = stringResource(R.string.ui_waiting_for_wifi_downloads_resume_automatically_ffd4a7),
                fontFamily = fontFamilyBody,
                fontSize = 11.sp,
                color = hInkMuted,
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            filtered.forEach { chapter ->
                val key = "$reciterId:${chapter.id}"
                val progress = downloadState[key]
                val downloading = progress?.isDownloading == true
                val done = remember(downloadState, reciterStates, reciterId, chapter.id) {
                    runCatching { packVm.isSurahDownloaded(reciterId, chapter.id) }.getOrDefault(false)
                }
                val queued = remember(enqueuedKeys, reciterId, chapter.id, downloading, done) {
                    enqueuedKeys.contains(key) && !downloading && !done
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(hSurface)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(hGoldSoft)
                            .padding(0.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = chapter.id.toString(),
                            fontFamily = fontFamilyMono,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = hGold,
                        )
                    }
                    Spacer(modifier = Modifier.size(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = chapter.nameSimple,
                            fontFamily = fontFamilyUi,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp,
                            color = hInk,
                        )
                        Text(
                            text = "${chapter.nameArabic} • ${chapter.versesCount} ayahs" +
                                if (downloading && progress != null && progress.total > 0)
                                    " • ${progress.downloaded}/${progress.total}"
                                else if (queued && waitingForWifi) " • Waiting for WiFi…"
                                else if (queued) " • Queued…" else "",
                            fontFamily = fontFamilyBody,
                            fontSize = 11.sp,
                            color = if (queued) hGold else hInkMuted,
                        )
                    }
                    when {
                        downloading -> {
                            val fraction = if (progress != null && progress.total > 0)
                                (progress.downloaded.toFloat() / progress.total).coerceIn(0f, 1f)
                            else null
                            if (fraction != null) {
                                CircularProgressIndicator(
                                    progress = fraction,
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.5.dp,
                                    color = hGold,
                                    trackColor = hBorderColor,
                                )
                            } else {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = hGold)
                            }
                            IconButton(onClick = { runCatching { packVm.cancelSurah(reciterId, chapter.id) } }, modifier = Modifier.size(30.dp)) {
                                Icon(imageVector = NurIcons.X, contentDescription = stringResource(R.string.ui_cancel_77dfd2), tint = hInkMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                        queued -> {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = hInkMuted)
                            IconButton(onClick = { runCatching { packVm.cancelSurah(reciterId, chapter.id) } }, modifier = Modifier.size(30.dp)) {
                                Icon(imageVector = NurIcons.X, contentDescription = stringResource(R.string.ui_cancel_77dfd2), tint = hInkMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                        done -> {
                            Icon(imageVector = NurIcons.CheckCircle2, contentDescription = stringResource(R.string.ui_downloaded_c61970), tint = hGreen, modifier = Modifier.size(20.dp))
                            IconButton(onClick = { runCatching { packVm.deleteSurah(reciterId, chapter.id) } }, modifier = Modifier.size(30.dp)) {
                                Icon(imageVector = NurIcons.X, contentDescription = stringResource(R.string.ui_delete_f6fdbe), tint = hInkMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                        else -> {
                            IconButton(
                                onClick = {
                                    runWithNotifPermission {
                                        val keys = runCatching { packVm.verseKeysFor(chapter.id) }.getOrDefault(emptyList())
                                        runCatching { packVm.downloadSurah(reciterId, chapter.id, keys, wifiOnly) }
                                    }
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(imageVector = NurIcons.Download, contentDescription = stringResource(R.string.ui_download_1_s_77eb17, chapter.nameSimple), tint = hGold, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
