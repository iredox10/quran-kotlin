package com.nur.quran.ui.components

import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.nur.quran.R
import com.nur.quran.ui.theme.ReaderSystemBars
import com.nur.quran.i18n.AppLanguages
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nur.quran.data.translation.TRANSLATION_EDITIONS
import com.nur.quran.data.translation.translationNameOf
import com.nur.quran.ui.components.audio.TranslationPickerRow
import com.nur.quran.ui.components.audio.ReciterLibraryPanel
import com.nur.quran.ui.components.audio.PackUiState
import com.nur.quran.ui.screens.*
import com.nur.quran.ui.viewmodels.SurahViewModel

private val TAFSIRS_LIST = listOf(
    169 to "Ibn Kathir (Abridged)",
    168 to "Ma'arif al-Qur'an",
    817 to "Tazkirul Quran",
    16 to "Tafsir al-Muyassar",
    14 to "Tafsir Ibn Kathir",
    15 to "Tafsir al-Tabari",
    93 to "Al-Tafsir al-Wasit"
)

private data class FontOption(val id: String, val name: String, val fontFamily: FontFamily)

private val ARABIC_FONT_OPTIONS = listOf(
    FontOption("kfgqpc-hafs", "KFGQPC Hafs", fontKfgqpcHafs),
    FontOption("uthman-taha-naskh", "Uthman Taha Naskh", fontUthmanTahaNaskh),
    FontOption("amiri-quran", "Amiri Quran", fontAmiri),
    FontOption("noto-naskh-arabic", "Noto Naskh Arabic", fontNoto),
    FontOption("scheherazade-new", "Scheherazade New", fontScheherazade)
)

@Composable
fun SettingsDrawer(
    viewModel: SurahViewModel,
    onDismiss: () -> Unit,
    onLinkTree: ((Uri) -> Unit)? = null,
    linkedSummary: String? = null,
    tafsirPacks: List<PackUiState> = emptyList(),
    onDownloadTafsir: (Int) -> Unit = {},
    onCancelTafsir: (Int) -> Unit = {},
    onDeleteTafsir: (Int) -> Unit = {},
    translationPacks: List<PackUiState> = emptyList(),
    onDownloadTranslation: (Int) -> Unit = {},
    onCancelTranslation: (Int) -> Unit = {},
    onDeleteTranslation: (Int) -> Unit = {},
    wordCachedCount: Int = 0,
    wordTotal: Int = 114,
    wordIsDownloading: Boolean = false,
    onDownloadAllWords: () -> Unit = {},
    onCancelAllWords: () -> Unit = {},
    wordProgressByTafsir: Map<Int, Pair<Int, Int>> = emptyMap(),
    wifiOnly: Boolean = true,
    onWifiOnlyChange: (Boolean) -> Unit = {},
    syncState: SyncUiState? = null,
    onBackup: () -> Unit = {},
    onRestore: () -> Unit = {},
    onLoginClick: () -> Unit = {},
    completedEvents: kotlinx.coroutines.flow.SharedFlow<String>? = null,
    readerControls: (@Composable () -> Unit)? = null
) {
    val arabicFontScale by viewModel.arabicFontScale.collectAsState()
    val translationFontScale by viewModel.translationFontScale.collectAsState()
    val lineHeightMultiplier by viewModel.lineHeightMultiplier.collectAsState()
    val selectedArabicFontName by viewModel.selectedArabicFontName.collectAsState()
    val activeTranslationId by viewModel.currentTranslationId.collectAsState()
    val currentReciterId by viewModel.currentReciterId.collectAsState()
    val currentTafsirId by viewModel.currentTafsirIdFlow.collectAsState()
    val wordTapBehavior by viewModel.wordTapBehavior.collectAsState()
    val mushafPreset by viewModel.mushafPreset.collectAsState()
    val isTranslationEnabled by viewModel.isTranslationEnabled.collectAsState()
    val currentMushaf = remember(mushafPreset) {
        com.nur.quran.data.mushaf.Mushaf.fromId(mushafPreset)
    }
    val preferredMushaf = com.nur.quran.data.mushaf.rememberReaderMushaf()
    val currentMushafName = when (preferredMushaf) {
        "warsh" -> "Warsh ‘an Nafi‘"
        "qaloon" -> "Qaloon ‘an Nafi‘"
        "madani-standard" -> stringResource(R.string.settings_madani_standard)
        "madani-tajweed" -> stringResource(R.string.settings_madani_tajweed)
        "uthmani-hafs" -> stringResource(R.string.mushaf_name_uthmani)
        "indopak" -> stringResource(R.string.settings_indopak)
        else -> currentMushaf.name
    }
    val isTajweedEffective by viewModel.isTajweedEffective.collectAsState()
    val keepScreenOn by viewModel.keepScreenOn.collectAsState()

    var activeTab by remember { mutableStateOf("general") }
    var activeSubView by remember { mutableStateOf<String?>(null) }
    var isVisible by remember { mutableStateOf(false) }

    val policyContext = LocalContext.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val selectedLanguageCode = remember { AppLanguages.selectedCode(policyContext) }

    // Pack completion toasts ("ready for offline use" — offline UX standard).
    LaunchedEffect(completedEvents) {
        completedEvents?.collect { message ->
            android.widget.Toast.makeText(policyContext, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(Unit) {
        isVisible = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        ReaderSystemBars()
        Box(modifier = Modifier.fillMaxSize()) {
            // Backdrop blur overlay matching web app
            AnimatedVisibility(
                visible = isVisible,
                enter = fadeIn(tween(250)),
                exit = fadeOut(tween(200))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
                        .clickable { onDismiss() }
                )
            }

            // Right-side sliding drawer panel matching web app (`aside className="fixed inset-y-0 right-0 max-w-[380px]"`)
            AnimatedVisibility(
                visible = isVisible,
                enter = slideInHorizontally(animationSpec = tween(300)) { width -> if (isRtl) -width else width },
                exit = slideOutHorizontally(animationSpec = tween(250)) { width -> if (isRtl) -width else width },
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = 380.dp)
                        .fillMaxWidth(0.85f),
                    color = hSurface,
                    shadowElevation = 16.dp
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Header matching web app SettingsDrawer header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(hSurface)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (activeSubView != null) {
                                    IconButton(
                                        onClick = { activeSubView = null },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = NurIcons.ArrowLeft,
                                            contentDescription = stringResource(R.string.settings_back),
                                            tint = hInk
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Column {
                                    Text(
                                        text = when (activeSubView) {
                                            "mushaf" -> stringResource(R.string.settings_choose_mushaf)
                                            "translation" -> stringResource(R.string.settings_choose_translation)
                                            "reciters" -> stringResource(R.string.settings_reciters)
                                            "font" -> stringResource(R.string.settings_choose_font)
                                            "language" -> stringResource(R.string.settings_app_language)
                                            "tafsir" -> stringResource(R.string.settings_choose_tafsir)
                                            else -> stringResource(R.string.settings_title)
                                        },
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = hInk,
                                        fontFamily = fontFamilyUi
                                    )
                                    if (activeSubView == null) {
                                        Text(
                                            text = stringResource(R.string.settings_subtitle),
                                            fontSize = 11.sp,
                                            color = hInkMuted,
                                            fontFamily = fontFamilyBody
                                        )
                                    }
                                }
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(NurIcons.X, contentDescription = stringResource(R.string.settings_close), tint = hInkMuted)
                            }
                        }

                        Divider(color = hBoneDark)

                        if (activeSubView == null) {
                            // The reader settings are focused on appearance and reading.
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(hCream)
                                    .border(1.dp, hBoneDark, RoundedCornerShape(12.dp))
                            ) {
                                listOf("general" to stringResource(R.string.settings_general), "reading" to stringResource(R.string.settings_reading)).forEach { (tabKey, label) ->
                                    val isSelected = activeTab == tabKey
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (isSelected) hGold else Color.Transparent)
                                            .clickable { activeTab = tabKey },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isSelected) Color.White else hInkMid
                                        )
                                    }
                                }
                            }

                            // Drawer Body Content Scrollable Area
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                            ) {
                                when (activeTab) {
                                    "general" -> {
                                        // Appearance Section
                                        Text(
                                            text = stringResource(R.string.settings_appearance),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = hInkMuted,
                                            letterSpacing = 1.sp,
                                            modifier = Modifier.padding(vertical = 6.dp)
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(hCream)
                                                .border(1.dp, hBoneDark, RoundedCornerShape(12.dp))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(40.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(if (!isDarkThemeGlobal) hGold else Color.Transparent)
                                                    .clickable {
                                                        isDarkThemeGlobal = false
                                                        // Persist: the surah screen re-reads this
                                                        // file on entry — without a write the
                                                        // choice reset to light on every surah change.
                                                        policyContext.getSharedPreferences("Settings", android.content.Context.MODE_PRIVATE)
                                                            .edit().putBoolean("is_dark_theme", false).apply()
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(imageVector = NurIcons.Sun, contentDescription = null, tint = if (!isDarkThemeGlobal) Color.White else hInkMid, modifier = Modifier.size(16.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(stringResource(R.string.settings_light), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (!isDarkThemeGlobal) Color.White else hInkMid)
                                                }
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(40.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(if (isDarkThemeGlobal) hGold else Color.Transparent)
                                                    .clickable {
                                                        isDarkThemeGlobal = true
                                                        policyContext.getSharedPreferences("Settings", android.content.Context.MODE_PRIVATE)
                                                            .edit().putBoolean("is_dark_theme", true).apply()
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(imageVector = NurIcons.Moon, contentDescription = null, tint = if (isDarkThemeGlobal) Color.White else hInkMid, modifier = Modifier.size(16.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(stringResource(R.string.settings_dark), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (isDarkThemeGlobal) Color.White else hInkMid)
                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(14.dp))

                                        // Essentials Section
                                        Text(
                                            text = stringResource(R.string.settings_essentials),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = hInkMuted,
                                            letterSpacing = 1.sp,
                                            modifier = Modifier.padding(vertical = 6.dp)
                                        )
                                        Card(
                                            shape = RoundedCornerShape(12.dp),
                                            colors = CardDefaults.cardColors(containerColor = hCream),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, hBoneDark)
                                        ) {
                                            Column {
                                                SettingsRowItem(
                                                    label = stringResource(R.string.settings_app_language),
                                                    value = if (selectedLanguageCode.isBlank()) stringResource(R.string.settings_system_language)
                                                        else AppLanguages.supported.firstOrNull { it.code == selectedLanguageCode }?.nativeName ?: selectedLanguageCode,
                                                    onClick = { activeSubView = "language" }
                                                )
                                                Divider(color = hBoneDark)
                                                SettingsRowItem(
                                                    label = stringResource(R.string.settings_mushaf),
                                                    value = currentMushafName,
                                                    onClick = { activeSubView = "mushaf" }
                                                )
                                                Divider(color = hBoneDark)
                                                SettingsRowItem(
                                                    label = stringResource(R.string.settings_translation),
                                                    value = translationNameOf(activeTranslationId),
                                                    onClick = { activeSubView = "translation" }
                                                )
                                                Divider(color = hBoneDark)
                                                SettingsRowItem(
                                                    label = stringResource(R.string.settings_reciter),
                                                    value = com.nur.quran.data.audio.Reciters.nameOf(currentReciterId),
                                                    onClick = { activeSubView = "reciters" }
                                                )
                                            }
                                        }
                                    }

                                    "reading" -> {
                                        // Text Preferences
                                        Text(
                                            text = stringResource(R.string.settings_text_preferences),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = hInkMuted,
                                            letterSpacing = 1.sp,
                                            modifier = Modifier.padding(vertical = 6.dp)
                                        )
                                        Card(
                                            shape = RoundedCornerShape(12.dp),
                                            colors = CardDefaults.cardColors(containerColor = hCream),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, hBoneDark)
                                        ) {
                                            Column {
                                                SettingsRowItem(
                                                    label = stringResource(R.string.settings_arabic_font),
                                                    value = selectedArabicFontName,
                                                    onClick = { activeSubView = "font" }
                                                )
                                                Divider(color = hBoneDark)
                                                SettingsRowItem(
                                                    label = stringResource(R.string.settings_tafsir),
                                                    value = TAFSIRS_LIST.find { it.first == currentTafsirId }?.second ?: "Ibn Kathir",
                                                    onClick = { activeSubView = "tafsir" }
                                                )
                                                Divider(color = hBoneDark)
                                                // Translation on/off (web: readingMode inverse).
                                                // Previously only in the legacy SurahScreen settings sheet.
                                                SettingsToggleItem(
                                                    label = stringResource(R.string.settings_translation),
                                                    subtitle = stringResource(R.string.settings_translation_description),
                                                    checked = isTranslationEnabled,
                                                    onToggle = { viewModel.toggleTranslation() }
                                                )
                                                Divider(color = hBoneDark)
                                                SettingsToggleItem(
                                                    label = if (currentMushaf.supportsTajweedToggle) stringResource(R.string.settings_tajweed)
                                                        else stringResource(R.string.settings_tajweed_unavailable),
                                                    checked = isTajweedEffective,
                                                    enabled = currentMushaf.supportsTajweedToggle,
                                                    onToggle = { viewModel.toggleTajweed() }
                                                )
                                                Divider(color = hBoneDark)
                                                SettingsToggleItem(
                                                    label = stringResource(R.string.settings_keep_screen_on),
                                                    subtitle = stringResource(R.string.settings_keep_screen_on_description),
                                                    checked = keepScreenOn,
                                                    onToggle = { viewModel.toggleKeepScreenOn() }
                                                )
                                                Divider(color = hBoneDark)

                                                // Word Hover/Tap Action Selector matching web app
                                                Column(modifier = Modifier.padding(14.dp)) {                                                    Text(
                                                        text = stringResource(R.string.settings_word_action),
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = hInk
                                                    )
                                                    Spacer(modifier = Modifier.height(8.dp))
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(hWhite)
                                                            .border(1.dp, hBoneDark, RoundedCornerShape(8.dp))
                                                    ) {
                                                        listOf("none" to stringResource(R.string.settings_none), "translation" to stringResource(R.string.settings_translation), "tajweed" to stringResource(R.string.settings_tajweed)).forEach { (actionKey, label) ->
                                                            val isSelected = wordTapBehavior == actionKey
                                                            Box(
                                                                modifier = Modifier
                                                                    .weight(1f)
                                                                    .height(32.dp)
                                                                    .clip(RoundedCornerShape(6.dp))
                                                                    .background(if (isSelected) hGold else Color.Transparent)
                                                                    .clickable { viewModel.setWordTapBehavior(actionKey) },
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                Text(
                                                                    text = label,
                                                                    fontSize = 11.sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    color = if (isSelected) Color.White else hInkMid
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                Divider(color = hBoneDark)
                                                // Word-by-word translations for offline tap (moved from Data tab).
                                                WordTranslationsRow(
                                                    cachedCount = wordCachedCount,
                                                    totalCount = wordTotal,
                                                    isDownloading = wordIsDownloading,
                                                    onDownloadClick = onDownloadAllWords,
                                                    onCancelClick = onCancelAllWords
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(14.dp))

                                        // Sizes Section matching web app sliders
                                        Text(
                                            text = stringResource(R.string.settings_sizes),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = hInkMuted,
                                            letterSpacing = 1.sp,
                                            modifier = Modifier.padding(vertical = 6.dp)
                                        )
                                        Card(
                                            shape = RoundedCornerShape(12.dp),
                                            colors = CardDefaults.cardColors(containerColor = hCream),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, hBoneDark)
                                        ) {
                                            Column(modifier = Modifier.padding(14.dp)) {
                                                if (readerControls != null) readerControls() else {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(stringResource(R.string.settings_arabic_size), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = hInk)
                                                    Text("${(arabicFontScale * 100).toInt()}%", fontSize = 12.sp, color = hInkMuted, fontFamily = fontFamilyMono)
                                                }
                                                Slider(
                                                    value = arabicFontScale,
                                                    onValueChange = { viewModel.updateArabicFontScale(it - arabicFontScale) },
                                                    valueRange = 0.7f..2.0f,
                                                    colors = SliderDefaults.colors(thumbColor = hGold, activeTrackColor = hGold)
                                                )
                                                }
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(stringResource(R.string.settings_translation_size), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = hInk)
                                                    Text("${(translationFontScale * 100).toInt()}%", fontSize = 12.sp, color = hInkMuted, fontFamily = fontFamilyMono)
                                                }
                                                Slider(
                                                    value = translationFontScale,
                                                    onValueChange = { viewModel.updateTranslationFontScale(it - translationFontScale) },
                                                    valueRange = 0.7f..2.0f,
                                                    colors = SliderDefaults.colors(thumbColor = hGold, activeTrackColor = hGold)
                                                )
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(stringResource(R.string.settings_line_spacing), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = hInk)
                                                    Text("${(lineHeightMultiplier * 100).toInt()}%", fontSize = 12.sp, color = hInkMuted, fontFamily = fontFamilyMono)
                                                }
                                                Slider(
                                                    value = lineHeightMultiplier,
                                                    onValueChange = { viewModel.updateLineHeightMultiplier(it - lineHeightMultiplier) },
                                                    valueRange = 1.0f..2.0f,
                                                    colors = SliderDefaults.colors(thumbColor = hGold, activeTrackColor = hGold)
                                                )
                                            }
                                        }
                                    }


                                }
                            }
                        } else {
                            // Sub-View Selection List matching web app pickers
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                when (activeSubView) {
                                    "language" -> {
                                        Text(stringResource(R.string.settings_language_description), fontFamily = fontFamilyBody,
                                            fontSize = 13.sp, color = hInkMid, modifier = Modifier.padding(bottom = 12.dp))
                                        AppLanguages.supported.forEach { language ->
                                            PickerItemRow(
                                                title = if (language.code.isBlank()) stringResource(R.string.settings_system_language) else language.nativeName,
                                                selected = selectedLanguageCode == language.code,
                                                onSelect = { AppLanguages.setLanguage(policyContext, language.code) }
                                            )
                                        }
                                    }
                                    "mushaf" -> {
                                        MushafPicker(selectedMushafId = mushafPreset, onSelect = { preset ->
                                            viewModel.setMushafPreset(preset)
                                            activeSubView = null
                                        })
                                    }
                                    "translation" -> {
                                        var translationQuery by remember { mutableStateOf("") }
                                        OutlinedTextField(
                                            value = translationQuery,
                                            onValueChange = { translationQuery = it },
                                            modifier = Modifier.fillMaxWidth(),
                                            placeholder = {
                                                Text(
                                                    text = stringResource(R.string.settings_search_translations),
                                                    color = hInkMuted,
                                                    fontFamily = fontFamilyBody,
                                                    fontSize = 14.sp
                                                )
                                            },
                                            singleLine = true,
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                        val translationFilter = translationQuery.trim().lowercase()
                                        val filteredEditions = if (translationFilter.isEmpty()) {
                                            TRANSLATION_EDITIONS
                                        } else {
                                            TRANSLATION_EDITIONS.filter {
                                                it.name.lowercase().contains(translationFilter) ||
                                                    it.language.lowercase().contains(translationFilter)
                                            }
                                        }
                                        val packByTranslationId = translationPacks.associateBy { it.id }
                                        filteredEditions.groupBy { it.language }.toSortedMap().forEach { (language, editions) ->
                                            Text(
                                                text = language.uppercase(),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = hInkMuted,
                                                letterSpacing = 1.sp,
                                                fontFamily = fontFamilyMono,
                                                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                                            )
                                            editions.sortedBy { it.name }.forEach { edition ->
                                                TranslationPickerRow(
                                                    title = edition.name,
                                                    subtitle = edition.language,
                                                    selected = activeTranslationId == edition.id,
                                                    pack = packByTranslationId[edition.id],
                                                    bundled = edition.id == com.nur.quran.data.translation.BundledTranslation.ID,
                                                    onSelect = {
                                                        val pack = packByTranslationId[edition.id]
                                                        if (edition.id == com.nur.quran.data.translation.BundledTranslation.ID ||
                                                            (pack != null && pack.total > 0 && pack.downloaded >= pack.total)) {
                                                            viewModel.setTranslationId(edition.id)
                                                            activeSubView = null
                                                        } else if (pack?.isDownloading != true) {
                                                            onDownloadTranslation(edition.id)
                                                        }
                                                    },
                                                    onDownload = { onDownloadTranslation(edition.id) },
                                                    onCancel = { onCancelTranslation(edition.id) },
                                                    onDelete = { onDeleteTranslation(edition.id) }
                                                )
                                            }
                                        }
                                    }
                                    "reciters" -> {
                                        ReciterLibraryPanel(
                                            selectedReciterId = currentReciterId,
                                            onSelectReciter = {
                                                viewModel.setReciterId(it)
                                                activeSubView = null
                                            }
                                        )
                                    }
                                    "font" -> {
                                        // Web: getMushafFontOptions — only compatible fonts listed.
                                        ARABIC_FONT_OPTIONS.filter {
                                            currentMushaf.supportedFontIds.contains(it.id)
                                        }.forEach { font ->
                                            val isSelected = selectedArabicFontName == font.name
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(if (isSelected) hGoldSoft else Color.Transparent)
                                                    .clickable {
                                                        viewModel.setSelectedArabicFontName(font.name)
                                                        activeSubView = null
                                                    }
                                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = font.name,
                                                            fontSize = 14.sp,
                                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                                            color = if (isSelected) hGold else hInk
                                                        )
                                                        Text(
                                                            text = stringResource(R.string.settings_font_compatible, currentMushafName),
                                                            fontSize = 11.sp,
                                                            color = hInkMuted
                                                        )
                                                    }
                                                    if (isSelected) {
                                                        Icon(imageVector = NurIcons.Check, contentDescription = null, tint = hGold, modifier = Modifier.size(16.dp))
                                                    }
                                                }
                                                Spacer(modifier = Modifier.height(6.dp))
                                                // Sample Arabic text rendered in the option's font family (matching web app sampleStyle)
                                                Text(
                                                    text = "بِسْمِ ٱللَّهِ ٱلرَّحْمَـٰنِ ٱلرَّحِيمِ",
                                                    fontSize = 20.sp,
                                                    fontFamily = font.fontFamily,
                                                    color = hGold,
                                                    modifier = Modifier.padding(top = 2.dp)
                                                )
                                            }
                                            Divider(color = hBoneDark)
                                        }
                                    }
                                    "tafsir" -> {
                                        val packById = tafsirPacks.associateBy { it.id }
                                        TAFSIRS_LIST.forEach { (tId, title) ->
                                            TafsirPickerRow(
                                                title = title,
                                                selected = tId == currentTafsirId,
                                                pack = packById[tId],
                                                onSelect = {
                                                    viewModel.setTafsirId(tId)
                                                    activeSubView = null
                                                },
                                                onDownload = { onDownloadTafsir(tId) },
                                                onCancel = { onCancelTafsir(tId) },
                                                onDelete = { onDeleteTafsir(tId) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsRowItem(
    label: String,
    value: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = hInk, modifier = Modifier.weight(.42f))
        Row(modifier = Modifier.weight(.58f), verticalAlignment = Alignment.CenterVertically) {
            Text(text = value, fontSize = 12.sp, color = hInkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            Spacer(modifier = Modifier.width(4.dp))
            Icon(imageVector = NurIcons.ChevronDown, contentDescription = null, tint = hInkMuted, modifier = Modifier.size(14.dp))
        }
    }
}

@Composable
private fun SettingsToggleItem(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    enabled: Boolean = true,
    subtitle: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onToggle() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) hInk else hInkMuted
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = hInkMuted,
                    lineHeight = 15.sp
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = { onToggle() },
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = hGold)
        )
    }
}

@Composable
private fun PickerItemRow(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit
) {    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) hGoldSoft else Color.Transparent)
            .clickable { onSelect() }
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) hGold else hInk
        )
        if (selected) {
            Icon(imageVector = NurIcons.Check, contentDescription = null, tint = hGold, modifier = Modifier.size(16.dp))
        }
    }
    Divider(color = hBoneDark)
}

/**
 * Word-by-word translations row (Reading → Text Preferences). Same icon
 * language as [TafsirPickerRow]: download arrow when idle, determinate
 * spinner + cancel while fetching, green check once all 114 chapters are
 * offline for tap-to-translate.
 */
@Composable
private fun WordTranslationsRow(
    cachedCount: Int,
    totalCount: Int,
    isDownloading: Boolean,
    onDownloadClick: () -> Unit,
    onCancelClick: () -> Unit
) {
    val isComplete = totalCount > 0 && cachedCount >= totalCount
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(R.string.settings_word_translations), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = hInk)
            Text(
                text = if (isComplete) stringResource(R.string.settings_word_downloaded, cachedCount, totalCount)
                else stringResource(R.string.settings_word_available, cachedCount, totalCount),
                fontSize = 11.sp,
                color = hInkMuted
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                isDownloading -> {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = hGold)
                    IconButton(onClick = onCancelClick, modifier = Modifier.size(28.dp)) {
                        Icon(imageVector = NurIcons.X, contentDescription = stringResource(R.string.settings_cancel_download), tint = hInkMuted, modifier = Modifier.size(16.dp))
                    }
                }
                isComplete -> {
                    Icon(imageVector = NurIcons.CheckCircle2, contentDescription = stringResource(R.string.settings_downloaded_offline), tint = hGreen, modifier = Modifier.size(18.dp))
                }
                else -> {
                    IconButton(onClick = onDownloadClick, modifier = Modifier.size(28.dp)) {
                        Icon(imageVector = NurIcons.Download, contentDescription = stringResource(R.string.settings_download_offline), tint = hGold, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
    if (isDownloading && totalCount > 0) {
        LinearProgressIndicator(
            progress = (cachedCount.toFloat() / totalCount).coerceIn(0f, 1f),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
            color = hGold,
            trackColor = hBoneDark
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}

/**
 * Tafsir picker row with inline offline-download controls (web: Reading →
 * Tafsir list). Icon states follow platform convention: download arrow when
 * idle, determinate spinner + cancel while fetching, green check + delete
 * once fully offline (pack includes word-by-word translations).
 */
@Composable
private fun TafsirPickerRow(
    title: String,
    selected: Boolean,
    pack: PackUiState?,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) hGoldSoft else Color.Transparent)
            .clickable { onSelect() }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        val downloaded = pack?.downloaded ?: 0
        val total = pack?.total ?: 114
        val isDownloaded = pack != null && total > 0 && downloaded >= total
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) hGold else hInk,
                modifier = Modifier.weight(1f)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selected) {
                    Icon(imageVector = NurIcons.Check, contentDescription = null, tint = hGold, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                }
                when {
                    pack?.isDownloading == true -> {
                        if (total > 0) {
                            Text(
                                text = "$downloaded/$total",
                                fontSize = 11.sp,
                                color = hInkMuted,
                                fontFamily = fontFamilyMono
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = hGold
                        )
                        IconButton(onClick = onCancel, modifier = Modifier.size(28.dp)) {
                            Icon(imageVector = NurIcons.X, contentDescription = stringResource(R.string.settings_cancel_download), tint = hInkMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                    isDownloaded -> {
                        Icon(imageVector = NurIcons.CheckCircle2, contentDescription = stringResource(R.string.settings_downloaded_offline), tint = hGreen, modifier = Modifier.size(18.dp))
                        IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                            Icon(imageVector = NurIcons.X, contentDescription = stringResource(R.string.settings_delete_download), tint = hInkMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                    else -> {
                        IconButton(onClick = onDownload, modifier = Modifier.size(28.dp)) {
                            Icon(imageVector = NurIcons.Download, contentDescription = stringResource(R.string.settings_download_offline), tint = hGold, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
        if (pack?.isDownloading == true && (pack.total) > 0) {
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = (pack.downloaded.toFloat() / pack.total).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = hGold,
                trackColor = hBoneDark
            )
        }
        val packError = pack?.error
        if (!packError.isNullOrBlank() && pack?.isDownloading != true && !isDownloaded) {
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = packError,
                    fontSize = 11.sp,
                    color = hRed,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDownload) {
                    Text(
                        text = stringResource(R.string.settings_retry),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = hGold
                    )
                }
            }
        }
    }
    Divider(color = hBoneDark)
}
