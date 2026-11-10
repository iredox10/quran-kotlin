package com.nur.quran.data.repository

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nur.quran.data.api.ApiTafsirVerse
import com.nur.quran.data.api.ApiTajweedVerse
import com.nur.quran.data.api.TafsirResponse
import com.nur.quran.data.api.TajweedResponse
import com.nur.quran.data.db.dao.QuranDao
import com.nur.quran.data.db.entities.ApiResponseCacheEntity
import com.nur.quran.data.db.entities.BookmarkEntity
import com.nur.quran.data.db.entities.ChapterEntity
import com.nur.quran.data.db.entities.CollectionEntity
import com.nur.quran.data.db.entities.CollectionItemEntity
import com.nur.quran.data.db.entities.ReadingSessionEntity
import com.nur.quran.data.db.entities.RecentlyReadEntity
import com.nur.quran.data.db.entities.VerseEntity
import com.nur.quran.data.db.entities.WordEntity
import com.nur.quran.data.db.isLoggableReadingSession
import com.nur.quran.data.db.utcDateKey
import com.nur.quran.data.words.WordPackManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import com.nur.quran.utils.TajweedProcessor

@Singleton
class QuranRepository @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val quranDao: QuranDao,
    private val rnApiClient: com.nur.quran.data.api.rn.RnApiClient,
    private val gson: Gson,
    private val wordPackManager: WordPackManager
) {

    init {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                repairBlankTranslations()
            } catch (_: Exception) {}
        }
    }

    // Helper to cache API responses in key-value table (offline-first: cache wins)
    private suspend inline fun <reified T> fetchWithOfflineCache(
        cacheKey: String,
        crossinline apiCall: suspend () -> T
    ): T = withContext(Dispatchers.IO) {
        val cachedEntry = quranDao.getCacheEntry(cacheKey)
        if (cachedEntry != null) {
            val type = object : TypeToken<T>() {}.type
            gson.fromJson<T>(cachedEntry.dataJson, type)
        } else {
            val networkResult = apiCall()
            val jsonString = gson.toJson(networkResult)
            quranDao.insertCacheEntry(ApiResponseCacheEntity(cacheKey, jsonString))
            networkResult
        }
    }

    suspend fun refreshReciters(allowNetwork: Boolean = false) = withContext(Dispatchers.IO) {
        val key = "render_reciters"
        fun apply(json: String) {
            val response = gson.fromJson(json, com.nur.quran.data.api.rn.RnRecitersResponse::class.java)
            com.nur.quran.data.audio.Reciters.applyManifest(response)
        }
        quranDao.getCacheEntry(key)?.let { runCatching { apply(it.dataJson) } }
        if (!allowNetwork) return@withContext
        try {
            val response = rnApiClient.getReciters()
            com.nur.quran.data.audio.Reciters.applyManifest(response)
            quranDao.insertCacheEntry(ApiResponseCacheEntity(key, gson.toJson(response)))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { /* Cached manifest and built-ins remain usable offline. */ }
    }

    // Chapters
    fun getChaptersFlow(): Flow<List<ChapterEntity>> = quranDao.getAllChapters()

    private fun apiChapterToEntity(apiChapter: com.nur.quran.data.api.ApiChapter) = ChapterEntity(
        id = apiChapter.id,
        nameSimple = apiChapter.name_simple,
        nameArabic = apiChapter.name_arabic,
        nameComplex = apiChapter.name_complex ?: apiChapter.name_simple,
        translatedName = apiChapter.translated_name?.name ?: "",
        revelationPlace = apiChapter.revelation_place ?: "",
        revelationOrder = apiChapter.revelation_order,
        versesCount = apiChapter.verses_count,
        pagesStart = apiChapter.pages?.firstOrNull() ?: 1,
        pagesEnd = apiChapter.pages?.lastOrNull() ?: 1
    )

    suspend fun refreshChapters() = ensureChaptersFromAssets()

    /** Seed chapters from the bundled asset when Room is empty. No network. */
    suspend fun ensureChaptersFromAssets() = withContext(Dispatchers.IO) {
        val existing = quranDao.getAllChapters().firstOrNull()
        if (!existing.isNullOrEmpty()) return@withContext
        try {
            val jsonString = context.assets.open("data/chapters.json").bufferedReader().use { it.readText() }
            val type = object : TypeToken<List<com.nur.quran.data.api.ApiChapter>>() {}.type
            val chapters: List<com.nur.quran.data.api.ApiChapter> = gson.fromJson(jsonString, type)
            quranDao.insertChapters(chapters.map(::apiChapterToEntity))
        } catch (_: Exception) {}
    }

    /**
     * Startup warm: parse the bundled JSONs into memory and seed chapters,
     * so the first surah open never pays parse/network cost. No network.
     */
    suspend fun warmOfflineCaches() = withContext(Dispatchers.IO) {
        try { getAllOfflineVerses() } catch (_: Exception) {}
        // Tafsir is parsed locally on demand; eagerly decoding its 11MB asset
        // competes with first-screen scrolling and causes avoidable GC pressure.
        try { ensureChaptersFromAssets() } catch (_: Exception) {}
        try { repairBlankTranslations() } catch (_: Exception) {}
    }

    /**
     * Seed a chapter's verses/words from bundled assets when Room is empty.
     * Returns true when verses are available afterwards. Never touches network —
     * used by every reader without any background network upgrade.
     */
    suspend fun ensureOfflineChapter(chapterId: Int): Boolean = withContext(Dispatchers.IO) {
        val existing = quranDao.getVersesByChapterDirect(chapterId)
        if (existing.isNotEmpty()) {
            val oldWords = quranDao.getWordsForVerses(existing.map { it.id })
            // Page readers may have seeded only part of this chapter. Complete it locally.
            val expected = offlineVersesByChapter[chapterId].orEmpty().mapTo(hashSetOf()) { it.verse_key }
            val missing = expected - existing.mapTo(hashSetOf()) { it.verseKey }
            val local = if (missing.isEmpty()) LocalPageContent(existing, oldWords) else {
                val (verses, words) = loadOfflineVersesFromAssets(chapterId)
                mergeLocalPage(LocalPageContent(existing, oldWords), LocalPageContent(verses, words))
            }
            val repaired = restoreBundledScripts(local.verses, local.words, onlyLegacy = true)
            val byId = existing.associateBy { it.id }
            val oldByVerse = oldWords.groupBy { it.verseId }
            val repairedByVerse = repaired.second.groupBy { it.verseId }
            val changed = repaired.first.filter { it != byId[it.id] || repairedByVerse[it.id] != oldByVerse[it.id] }
            val changedIds = changed.map { it.id }.toSet()
            if (changed.isNotEmpty()) quranDao.replaceVersesAndWords(changed, repaired.second.filter { it.verseId in changedIds })
            if (existing.any { it.translation.isNullOrBlank() }) {
                repairBlankTranslations()
            }
            return@withContext true
        }
        return@withContext try {
            val (offlineVerses, offlineWords) = loadOfflineVersesFromAssets(chapterId)
            if (offlineVerses.isNotEmpty()) {
                quranDao.insertVersesAndWords(offlineVerses, offlineWords)
                true
            } else false
        } catch (_: Exception) { false }
    }

    // Verses by Chapter
    fun getVersesByChapterFlow(chapterId: Int): Flow<List<VerseEntity>> = quranDao.getVersesByChapter(chapterId).map { verses ->
        backfillBlankTranslations(verses, 20)
    }

    suspend fun getVersesByChapterDirect(chapterId: Int): List<VerseEntity> = withContext(Dispatchers.IO) {
        val verses = quranDao.getVersesByChapterDirect(chapterId)
        val selected = context.getSharedPreferences("hifdh_settings", android.content.Context.MODE_PRIVATE)
            .getInt("translation_id", 20)
        applyPackedTranslation(verses, selected)
    }

    suspend fun getVersesByKey(keys: List<String>): List<VerseEntity> = withContext(Dispatchers.IO) {
        val existing = quranDao.getVersesByKey(keys)
        val missing = keys.toSet() - existing.mapTo(hashSetOf()) { it.verseKey }
        missing.mapNotNull { it.substringBefore(":").toIntOrNull() }.distinct().forEach { ensureOfflineChapter(it) }
        resolveReaderTranslations(quranDao.getVersesByKey(keys), context.getSharedPreferences("hifdh_settings", 0).getInt("translation_id", 20))
    }

    /** Local history context uses matching bundled Madani scripts and the active translation. */
    suspend fun getHistoryVerses(keys: List<String>): List<VerseEntity> = withContext(Dispatchers.IO) {
        restoreBundledScripts(getVersesByKey(keys), emptyList(), onlyLegacy = true).first
    }

    suspend fun memorizationInventory(): Map<String, Int> = withContext(Dispatchers.IO) {
        getAllOfflineVerses().associate { it.verse_key to (it.text_uthmani.orEmpty().split(Regex("\\s+")).count { word -> word.isNotBlank() }) }
    }

    /** First ayah anchored to each next Madani page; reference comes only from bundled data. */
    suspend fun memorizationPageTransitions(chapter: Int): List<String> = withContext(Dispatchers.IO) {
        val verses = getAllOfflineVerses()
        verses.zipWithNext().filter { (previous, next) ->
            previous.page_number != next.page_number && next.verse_key.substringBefore(":").toIntOrNull() == chapter &&
                next.verse_key.substringAfter(":").toIntOrNull() != 1
        }.map { it.second.verse_key }
    }

    /**
     * Packed-translation read: single verse text for [translationId] from the
     * `translation_texts` table (filled by the pack manager). Null on any miss
     * so callers can fall back to the verse row's embedded translation.
     */
    suspend fun getStoredTranslation(translationId: Int, verseKey: String): String? =
        withContext(Dispatchers.IO) {
            runCatching { quranDao.getTranslationText(translationId, verseKey) }.getOrNull()
        }

    /** Select edition-specific text rather than the shared verse row's previous edition. */
    suspend fun resolveReaderTranslations(verses: List<VerseEntity>, translationId: Int): List<VerseEntity> = withContext(Dispatchers.IO) {
        if (verses.isEmpty()) return@withContext verses
        val keys = verses.map { it.verseKey }
        val texts = quranDao.getTranslationTexts(translationId, keys).associate { it.verseKey to it.text }.toMutableMap()
        if (translationId == com.nur.quran.data.translation.BundledTranslation.ID) {
            texts.putAll(com.nur.quran.data.translation.BundledTranslation.texts(context))
        }
        verses.map { verse -> verse.copy(translation = texts[verse.verseKey]?.takeIf { it.isNotBlank() }
            ?: offlineTranslationsByVerseKey[verse.verseKey]) }
    }

    /** Sharing reads the active local edition directly, never a reader status message. */
    suspend fun getShareTranslation(translationId: Int, verseKey: String): String? = withContext(Dispatchers.IO) {
        if (translationId == com.nur.quran.data.translation.BundledTranslation.ID) {
            return@withContext offlineTranslationsByVerseKey[verseKey]
        }
        quranDao.getTranslationText(translationId, verseKey)?.takeIf { it.isNotBlank() }
            ?: offlineTranslationsByVerseKey[verseKey]?.takeIf { it.isNotBlank() }
    }

    private val offlineTranslationsByVerseKey: Map<String, String> by lazy {
        com.nur.quran.data.translation.BundledTranslation.texts(context)
    }

    suspend fun repairBlankTranslations() = withContext(Dispatchers.IO) {
        val versesWithBlankTranslations = quranDao.getVersesWithBlankTranslations()
        if (versesWithBlankTranslations.isEmpty()) return@withContext
        val repaired = versesWithBlankTranslations.mapNotNull { verse ->
            val fallback = offlineTranslationsByVerseKey[verse.verseKey]
            if (!fallback.isNullOrBlank()) {
                verse.copy(translation = fallback)
            } else null
        }
        if (repaired.isNotEmpty()) {
            quranDao.updateVerses(repaired)
        }
    }

    /**
     * Fill every verse whose [VerseEntity.translation] is blank from the packed
     * `translation_texts` table or the bundled offline asset fallback.
     * Exactly ONE batched `IN` query (no per-verse N+1). Already-filled
     * verses return untouched with zero queries. Never throws.
     */
    private suspend fun backfillBlankTranslations(
        verses: List<VerseEntity>,
        translationId: Int
    ): List<VerseEntity> {
        if (verses.isEmpty()) return verses
        return try {
            com.nur.quran.data.TranslationFallback.backfillPageTranslations(
                verses = verses,
                overrideExisting = false,
                fetchPacked = { keys ->
                    quranDao.getTranslationTexts(translationId, keys)
                        .associateBy({ it.verseKey }, { it.text })
                },
                offlineByKey = { offlineTranslationsByVerseKey[it] }
            )
        } catch (_: Exception) {
            verses
        }
    }

    /**
     * Apply packed `translation_texts` for [translationId], overriding stale row
     * text. Offline asset rows carry baked-in Haleem text (non-blank), so a
     * blank-only backfill would never apply the pack — the pack is the source
     * of truth for its own edition. Falls back to blank-fill when the pack has
     * no rows for this chapter. Never throws.
     */
    private suspend fun applyPackedTranslation(
        verses: List<VerseEntity>,
        translationId: Int
    ): List<VerseEntity> {
        if (verses.isEmpty()) return verses
        if (translationId == com.nur.quran.data.translation.BundledTranslation.ID) {
            return verses.map { it.copy(translation = offlineTranslationsByVerseKey[it.verseKey] ?: it.translation) }
        }
        return try {
            com.nur.quran.data.TranslationFallback.backfillPageTranslations(
                verses = verses,
                overrideExisting = true,
                fetchPacked = { keys ->
                    quranDao.getTranslationTexts(translationId, keys)
                        .associateBy({ it.verseKey }, { it.text })
                },
                offlineByKey = { offlineTranslationsByVerseKey[it] }
            )
        } catch (_: Exception) {
            verses
        }
    }

    /** Last translationId successfully fetched per chapter (session memory). */
    private val translationByChapter = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    fun getVersesByPageFlow(pageNumber: Int): Flow<List<VerseEntity>> = quranDao.getVersesByPage(pageNumber)

    /** One-shot verse read (legacy callers). Prefer [getPageVerses] on swipe paths. */
    suspend fun getVersesByPage(pageNumber: Int, mushafId: String? = null, translationId: Int = 20): List<VerseEntity> =
        getPageVerses(pageNumber, mushafId, translationId).verses

    /** Atomic page snapshot: verses + words, so a paint never tears. */
    data class PageVerses(
        val verses: List<VerseEntity>,
        val wordsMap: Map<Int, List<WordEntity>>
    )

    /** Room + bundled Quran content always precede the network, including on a cold page. */
    suspend fun getPageVerses(pageNumber: Int, mushafId: String? = null, translationId: Int = 20): PageVerses = withContext(Dispatchers.IO) {
        val mushaf = com.nur.quran.data.mushaf.Mushaf.forReading(mushafId)
        val bundle = quranDao.getPageBundle(pageNumber, translationId)
        val content = loadPageOfflineFirst(
            cached = LocalPageContent(bundle.verses, bundle.words),
            bundled = {
                val (verses, words) = loadOfflineVersesForPage(pageNumber)
                LocalPageContent(verses, words)
            },
            persist = { quranDao.replaceVersesAndWords(it.verses, it.words) },
            network = { error("Bundled Quran page $pageNumber is unavailable") },
        )
        val repaired = restoreBundledScripts(content.verses, content.words, onlyLegacy = true)
        if (repaired.first != content.verses || repaired.second != content.words) {
            quranDao.replaceVersesAndWords(repaired.first, repaired.second)
        }
        val merged = resolveReaderTranslations(repaired.first, translationId)
        PageVerses(merged, repaired.second.groupBy { it.verseId })
    }

    private suspend fun fetchNetworkPage(pageNumber: Int, translationId: Int, mushafApiId: Int): LocalPageContent {
        val response = rnApiClient.getPage(pageNumber, translationId, mushafApiId)
        check(response.verses.isNotEmpty()) { "Page $pageNumber is unavailable" }
        val verseEntities = mutableListOf<VerseEntity>()
        val wordEntities = mutableListOf<WordEntity>()

        for (apiVerse in response.verses) {
            val wordsUthmani = apiVerse.words?.joinToString(" ") { it.text_uthmani ?: "" }?.trim() ?: ""
            val wordsIndopak = apiVerse.words?.joinToString(" ") { it.text_indopak ?: "" }?.trim() ?: ""
            val wordsQpcHafs = apiVerse.words?.joinToString(" ") { it.text_qpc_hafs ?: "" }?.trim() ?: ""

            val uthmani = if (wordsUthmani.isNotBlank()) wordsUthmani else (apiVerse.text_uthmani ?: "")
            val indopak = if (wordsIndopak.isNotBlank()) wordsIndopak else (apiVerse.text_indopak ?: "")
            val qpcHafs = if (wordsQpcHafs.isNotBlank()) wordsQpcHafs else (apiVerse.text_qpc_hafs ?: "")

            verseEntities.add(
                VerseEntity(
                    id = apiVerse.id,
                    chapterId = apiVerse.verse_key.split(":")[0].toIntOrNull() ?: 1,
                    verseNumber = apiVerse.verse_number,
                    verseKey = apiVerse.verse_key,
                    textUthmani = if (uthmani.isNotBlank()) uthmani else (apiVerse.words?.joinToString(" ") { it.text_uthmani_tajweed ?: "" } ?: ""),
                    textIndopak = indopak,
                    textQpcHafs = qpcHafs,
                    pageNumber = apiVerse.page_number ?: pageNumber,
                    juzNumber = apiVerse.juz_number ?: 1,
                    translation = apiVerse.translations?.firstOrNull()?.text?.takeIf { it.isNotBlank() } ?: offlineTranslationsByVerseKey[apiVerse.verse_key]
                )
            )

            apiVerse.words?.forEach { apiWord ->
                wordEntities.add(
                    WordEntity(
                        id = apiWord.id,
                        verseId = apiVerse.id,
                        position = apiWord.position,
                        textUthmani = apiWord.text_uthmani,
                        textIndopak = apiWord.text_indopak,
                        textQpcHafs = apiWord.text_qpc_hafs,
                        textUthmaniTajweed = apiWord.text_uthmani_tajweed,
                        translation = apiWord.translation?.text,
                        transliteration = apiWord.transliteration?.text,
                        charTypeName = apiWord.char_type_name,
                        lineNumber = apiWord.line_number ?: 0
                    )
                )
            }
        }
        return LocalPageContent(verseEntities, wordEntities)
    }

    data class OfflineVerseItem(
        val id: Int,
        val verse_key: String,
        val text_uthmani: String?,
        val text_indopak: String?,
        val page_number: Int?,
        val juz_number: Int?,
        val translation: String?,
        val text_uthmani_tajweed: String? = null
    )

    data class OfflineTafsirItem(
        val verse_key: String,
        val text: String,
        val resource_id: Int
    )

    /** The ayah-end digits embedded in the tajweed html, e.g. <span class=end>١</span>. */
    private fun extractEndMarkerDigits(tajweedHtml: String): String {
        return Regex(
            """<(span|tajweed|rule)\s+class=['"]?end['"]?>([^<]*)</(span|tajweed|rule)>""",
            RegexOption.IGNORE_CASE
        ).find(tajweedHtml)?.groupValues?.getOrNull(2)?.trim() ?: ""
    }

    private fun isArabicDigitText(text: String): Boolean {
        return text.isNotBlank() && text.all { it in '٠'..'٩' || it.isDigit() }
    }

    /** Cached parsed offline data to avoid re-parsing the large JSON on every call */
    @Volatile
    private var cachedOfflineVerses: List<OfflineVerseItem>? = null

    private val offlineVersesLock = Any()
    private fun getAllOfflineVerses(): List<OfflineVerseItem> = synchronized(offlineVersesLock) {
        cachedOfflineVerses?.let { return@synchronized it }
        try {
            val jsonString = context.assets.open("data/quran_full.json").bufferedReader().use { it.readText() }
            val type = object : TypeToken<List<OfflineVerseItem>>() {}.type
            val all: List<OfflineVerseItem> = gson.fromJson(jsonString, type)
            cachedOfflineVerses = all
            all
        } catch (e: Exception) {
            emptyList()
        }
    }

    private val bundledScripts = object : LinkedHashMap<Int, Map<String, com.nur.quran.data.api.ApiVerse>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Map<String, com.nur.quran.data.api.ApiVerse>>?): Boolean = size > 8
    }

    @Synchronized
    private fun chapterScripts(chapterId: Int): Map<String, com.nur.quran.data.api.ApiVerse> =
        bundledScripts.getOrPut(chapterId) {
            try {
                context.assets.open("data/words/$chapterId.json").bufferedReader().use {
                    com.nur.quran.data.api.rn.RnContent.parseWordsPack(gson.fromJson(it, com.google.gson.JsonObject::class.java)).verses.associateBy { verse -> verse.verse_key }
                }
            } catch (_: Exception) { emptyMap() }
        }

    /** Also repairs old offline rows in place; bookmarks and other user data are untouched. */
    private fun restoreBundledScripts(
        verses: List<VerseEntity>, words: List<WordEntity>, onlyLegacy: Boolean = false,
    ): Pair<List<VerseEntity>, List<WordEntity>> {
        val byVerse = words.groupBy { it.verseId }
        val repaired = mutableMapOf<Int, Pair<VerseEntity, List<WordEntity>>>()
        for (verse in verses) {
            val legacy = verse.textQpcHafs.isNullOrBlank() || verse.textQpcHafs == verse.textUthmani ||
                byVerse[verse.id].orEmpty().any { it.textQpcHafs == it.textUthmani && it.textQpcHafs?.contains('\u06df') == true }
            if (onlyLegacy && !legacy) continue
            val bundled = chapterScripts(verse.chapterId)[verse.verseKey] ?: continue
            withBundledQuranScript(verse, bundled)?.let { replacement ->
                if (replacement.first != verse || replacement.second != byVerse[verse.id]) repaired[verse.id] = replacement
            }
        }
        return verses.map { repaired[it.id]?.first ?: it } to
            (words.filterNot { it.verseId in repaired } + repaired.values.flatMap { it.second })
    }

    private fun loadOfflineVersesFromAssets(chapterId: Int): Pair<List<VerseEntity>, List<WordEntity>> {
        return try {
            val filtered = offlineVersesByChapter[chapterId].orEmpty()
            val verseEntities = mutableListOf<VerseEntity>()
            val wordEntities = mutableListOf<WordEntity>()

            for (item in filtered) {
                val vNum = item.verse_key.split(":")[1].toIntOrNull() ?: 1
                val uthmani = item.text_uthmani ?: ""
                val indopak = if (!item.text_indopak.isNullOrBlank()) item.text_indopak else uthmani

                verseEntities.add(
                    VerseEntity(
                        id = item.id,
                        chapterId = chapterId,
                        verseNumber = vNum,
                        verseKey = item.verse_key,
                        textUthmani = uthmani,
                        textIndopak = indopak,
                        textQpcHafs = uthmani,
                        pageNumber = item.page_number ?: 1,
                        juzNumber = item.juz_number ?: 1,
                        translation = item.translation
                    )
                )

                // Generate WordEntity objects from tajweed HTML and plain text
                val tajweedHtml = item.text_uthmani_tajweed ?: ""
                val plainWords = uthmani.split("\\s+".toRegex()).filter { it.isNotBlank() }
                val tajweedWords = if (tajweedHtml.isNotBlank())
                    TajweedProcessor.splitTajweedHtmlIntoWords(tajweedHtml)
                else emptyList()
                val endMarkerDigits = extractEndMarkerDigits(tajweedHtml)

                plainWords.forEachIndexed { wordIdx, wordText ->
                    val wordTajweed = tajweedWords.getOrNull(wordIdx)
                    // Only the ayah digit is a true end marker; pause marks (ۚ ۖ etc.) are word text.
                    val isEndMarker = isArabicDigitText(wordText)
                    wordEntities.add(
                        WordEntity(
                            id = item.id * 100 + wordIdx + 1,
                            verseId = item.id,
                            position = wordIdx + 1,
                            textUthmani = wordText,
                            textIndopak = indopak.split("\\s+".toRegex()).filter { it.isNotBlank() }.getOrNull(wordIdx),
                            textQpcHafs = wordText,
                            textUthmaniTajweed = wordTajweed,
                            translation = null,
                            transliteration = null,
                            charTypeName = if (isEndMarker) "end" else "word"
                        )
                    )
                }

                // The ayah-end digit lives in the tajweed html end span, not in the plain text.
                if (endMarkerDigits.isNotBlank() && plainWords.none { isArabicDigitText(it) }) {
                    wordEntities.add(
                        WordEntity(
                            id = item.id * 100 + plainWords.size + 1,
                            verseId = item.id,
                            position = plainWords.size + 1,
                            textUthmani = endMarkerDigits,
                            textIndopak = endMarkerDigits,
                            textQpcHafs = endMarkerDigits,
                            textUthmaniTajweed = endMarkerDigits,
                            translation = null,
                            transliteration = null,
                            charTypeName = "end"
                        )
                    )
                }
            }
            restoreBundledScripts(verseEntities, wordEntities)
        } catch (e: Exception) {
            Pair(emptyList(), emptyList())
        }
    }

    /**
     * Load verses for a specific page from the offline asset.
     */
    private val offlineVersesByChapter by lazy { getAllOfflineVerses().groupBy { it.verse_key.substringBefore(":").toInt() } }
    private val offlineVersesByPage by lazy { getAllOfflineVerses().groupBy { it.page_number } }

    private fun loadOfflineVersesForPage(pageNumber: Int): Pair<List<VerseEntity>, List<WordEntity>> {
        return try {
            val filtered = offlineVersesByPage[pageNumber].orEmpty()
            val verseEntities = mutableListOf<VerseEntity>()
            val wordEntities = mutableListOf<WordEntity>()

            for (item in filtered) {
                val parts = item.verse_key.split(":")
                val chapId = parts[0].toIntOrNull() ?: 1
                val vNum = parts.getOrNull(1)?.toIntOrNull() ?: 1
                val uthmani = item.text_uthmani ?: ""
                val indopak = if (!item.text_indopak.isNullOrBlank()) item.text_indopak else uthmani

                verseEntities.add(
                    VerseEntity(
                        id = item.id,
                        chapterId = chapId,
                        verseNumber = vNum,
                        verseKey = item.verse_key,
                        textUthmani = uthmani,
                        textIndopak = indopak,
                        textQpcHafs = uthmani,
                        pageNumber = item.page_number ?: pageNumber,
                        juzNumber = item.juz_number ?: 1,
                        translation = item.translation
                    )
                )

                // Generate WordEntity objects
                val tajweedHtml = item.text_uthmani_tajweed ?: ""
                val plainWords = uthmani.split("\\s+".toRegex()).filter { it.isNotBlank() }
                val tajweedWords = if (tajweedHtml.isNotBlank())
                    TajweedProcessor.splitTajweedHtmlIntoWords(tajweedHtml)
                else emptyList()
                val endMarkerDigits = extractEndMarkerDigits(tajweedHtml)

                plainWords.forEachIndexed { wordIdx, wordText ->
                    val wordTajweed = tajweedWords.getOrNull(wordIdx)
                    // Only the ayah digit is a true end marker; pause marks (ۚ ۖ etc.) are word text.
                    val isEndMarker = isArabicDigitText(wordText)
                    wordEntities.add(
                        WordEntity(
                            id = item.id * 100 + wordIdx + 1,
                            verseId = item.id,
                            position = wordIdx + 1,
                            textUthmani = wordText,
                            textIndopak = indopak.split("\\s+".toRegex()).filter { it.isNotBlank() }.getOrNull(wordIdx),
                            textQpcHafs = wordText,
                            textUthmaniTajweed = wordTajweed,
                            translation = null,
                            transliteration = null,
                            charTypeName = if (isEndMarker) "end" else "word"
                        )
                    )
                }

                // The ayah-end digit lives in the tajweed html end span, not in the plain text.
                if (endMarkerDigits.isNotBlank() && plainWords.none { isArabicDigitText(it) }) {
                    wordEntities.add(
                        WordEntity(
                            id = item.id * 100 + plainWords.size + 1,
                            verseId = item.id,
                            position = plainWords.size + 1,
                            textUthmani = endMarkerDigits,
                            textIndopak = endMarkerDigits,
                            textQpcHafs = endMarkerDigits,
                            textUthmaniTajweed = endMarkerDigits,
                            translation = null,
                            transliteration = null,
                            charTypeName = "end"
                        )
                    )
                }
            }
            restoreBundledScripts(verseEntities, wordEntities)
        } catch (e: Exception) {
            Pair(emptyList(), emptyList())
        }
    }

    /** Cached parsed tafsir data to avoid re-reading the large JSON on every call */
    @Volatile
    private var cachedOfflineTafsirs: List<OfflineTafsirItem>? = null

    private val offlineTafsirLock = Any()
    private fun getAllOfflineTafsirs(): List<OfflineTafsirItem> = synchronized(offlineTafsirLock) {
        cachedOfflineTafsirs?.let { return@synchronized it }
        try {
            val jsonString = context.assets.open("data/tafsir_ibn_kathir.json").bufferedReader().use { it.readText() }
            val type = object : TypeToken<List<OfflineTafsirItem>>() {}.type
            val parsed: List<OfflineTafsirItem> = gson.fromJson(jsonString, type)
            val supplements: List<OfflineTafsirItem> = context.assets.open("data/tafsir_ibn_kathir_supplement.json")
                .bufferedReader().use { gson.fromJson(it, type) }
            val completed = completeBundledTafsir((parsed + supplements).map {
                ApiTafsirVerse(it.verse_key, it.text, it.resource_id)
            }).map { OfflineTafsirItem(it.verse_key, it.text, it.resource_id) }
            cachedOfflineTafsirs = completed
            completed
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Load tafsir from the bundled offline asset.
     */
    private fun loadOfflineTafsirFromAssets(chapterId: Int): TafsirResponse {
        return try {
            val allTafsirs = getAllOfflineTafsirs()
            val filtered = allTafsirs.filter {
                it.verse_key.split(":").firstOrNull()?.toIntOrNull() == chapterId
            }.map { item ->
                ApiTafsirVerse(verse_key = item.verse_key, text = item.text, resource_id = item.resource_id)
            }
            TafsirResponse(tafsirs = filtered)
        } catch (e: Exception) {
            TafsirResponse(tafsirs = emptyList())
        }
    }

    /**
     * Build a TajweedResponse from offline asset data for a chapter.
     */
    private fun loadOfflineTajweedFromAssets(chapterId: Int): TajweedResponse {
        return try {
            val tajweedVerses = offlineVersesByChapter[chapterId].orEmpty()
                .filter { !it.text_uthmani_tajweed.isNullOrBlank() }
                .map { ApiTajweedVerse(id = it.id, verse_key = it.verse_key, text_uthmani_tajweed = it.text_uthmani_tajweed!!) }
            TajweedResponse(verses = tajweedVerses)
        } catch (e: Exception) {
            TajweedResponse(verses = emptyList())
        }
    }

    suspend fun refreshVersesByChapter(chapterId: Int, translationId: Int, mushafId: String? = null) = withContext(Dispatchers.IO) {
        val mushaf = com.nur.quran.data.mushaf.Mushaf.forReading(mushafId)
        var existing = quranDao.getVersesByChapter(chapterId).firstOrNull()
        if (existing.isNullOrEmpty()) {
            val (offlineVerses, offlineWords) = loadOfflineVersesFromAssets(chapterId)
            if (offlineVerses.isNotEmpty()) {
                quranDao.insertVersesAndWords(offlineVerses, offlineWords)
                existing = offlineVerses
            }
        }
        // If verses were fetched for a different mushaf (line numbers differ),
        // force a refetch so page-accurate layout matches the printed edition.
        val storedMushaf = quranDao.getCacheEntry("verses_mushaf_$chapterId")?.dataJson
        val mushafMismatch = storedMushaf != null && storedMushaf.isNotBlank() && storedMushaf != mushaf.id
        // Cached rows may hold a DIFFERENT translation than requested (single
        // translation column) — only skip the network when they match it.
        if (!mushafMismatch && !existing.isNullOrEmpty() && existing.none { it.textUthmani.isNullOrBlank() }
            && existing.any { !it.translation.isNullOrBlank() }
            && translationByChapter[chapterId] == translationId) {
            // Still backfill missing line numbers if words lack them and we are online-capable.
            val wordSample = existing.take(3).flatMap {
                try { quranDao.getWordsForVerse(it.id) } catch (_: Exception) { emptyList() }
            }
            if (wordSample.isNotEmpty() && wordSample.all { it.lineNumber == 0 }) {
                // Fall through to network refetch to obtain line_number.
            } else {
                return@withContext
            }
        }
        try {
            val effectiveTranslationId = translationId
            val response = rnApiClient.getVerses(
                chapterId, tajweed = true, translation = translationId, mushaf = mushaf.apiMushafId
            )
            val tajweedResponse = com.nur.quran.data.api.rn.RnContent.tajweedFromVerses(response.verses)
            // Store for getTajweedHtmlForChapter's offline cache (same key/format as
            // fetchWithOfflineCache) so the UI's tajweed load doesn't re-hit network.
            if (tajweedResponse != null) {
                try {
                    quranDao.insertCacheEntry(
                        ApiResponseCacheEntity("tajweed_chapter_$chapterId", gson.toJson(tajweedResponse))
                    )
                } catch (_: Exception) {}
            }
            val tajweedMap = tajweedResponse?.verses?.associate { it.verse_key to it.text_uthmani_tajweed } ?: emptyMap()
            
            val verseEntities = mutableListOf<VerseEntity>()
            val wordEntities = mutableListOf<WordEntity>()

            for (apiVerse in response.verses) {
                val verseEntity = VerseEntity(
                    id = apiVerse.id,
                    chapterId = chapterId,
                    verseNumber = apiVerse.verse_number,
                    verseKey = apiVerse.verse_key,
                    textUthmani = apiVerse.words?.joinToString(" ") { it.text_uthmani ?: "" } ?: "",
                    textIndopak = apiVerse.words?.joinToString(" ") { it.text_indopak ?: "" } ?: "",
                    textQpcHafs = apiVerse.words?.joinToString(" ") { it.text_qpc_hafs ?: "" } ?: "",
                    pageNumber = apiVerse.page_number,
                    juzNumber = apiVerse.juz_number,
                    translation = apiVerse.translations?.firstOrNull()?.text?.takeIf { it.isNotBlank() } ?: offlineTranslationsByVerseKey[apiVerse.verse_key],
                    audioUrl = apiVerse.audio?.url
                )
                verseEntities.add(verseEntity)

                val verseTajweedHtml = tajweedMap[apiVerse.verse_key]
                val wordTajweedList = verseTajweedHtml?.let { TajweedProcessor.splitTajweedHtmlIntoWords(it) } ?: emptyList()

                apiVerse.words?.forEachIndexed { index, apiWord ->
                    val wordTajweed = if (index < wordTajweedList.size) wordTajweedList[index] else null
                    wordEntities.add(
                        WordEntity(
                            id = apiWord.id,
                            verseId = apiVerse.id,
                            position = apiWord.position,
                            textUthmani = apiWord.text_uthmani,
                            textIndopak = apiWord.text_indopak,
                            textQpcHafs = apiWord.text_qpc_hafs,
                            textUthmaniTajweed = apiWord.text_uthmani_tajweed ?: wordTajweed,
                            translation = apiWord.translation?.text,
                            transliteration = apiWord.transliteration?.text,
                            charTypeName = apiWord.char_type_name,
                            lineNumber = apiWord.line_number ?: 0
                        )
                    )
                }
            }

            quranDao.replaceVersesAndWords(
                backfillBlankTranslations(verseEntities, effectiveTranslationId),
                wordEntities
            )
            quranDao.insertCacheEntry(ApiResponseCacheEntity("verses_mushaf_$chapterId", mushaf.id))
            translationByChapter[chapterId] = effectiveTranslationId
        } catch (e: Exception) {
            // Offline fallback: bundled asset rows carry baked-in default text,
            // so override (not just blank-fill) from the packed edition when
            // the user downloaded it — otherwise activation never applies.
            val (offlineVerses, offlineWords) = loadOfflineVersesFromAssets(chapterId)
            if (offlineVerses.isNotEmpty()) {
                quranDao.insertVersesAndWords(applyPackedTranslation(offlineVerses, translationId), offlineWords)
            }
        }
    }

    // Words
    suspend fun getWordsForVerse(verseId: Int): List<WordEntity> = quranDao.getWordsForVerse(verseId)

    /**
     * Offline-first word cache ensure: returns true when the chapter's words
     * carry translations (cached or freshly downloaded). Never throws except
     * [CancellationException].
     */
    suspend fun ensureChapterWordsCached(chapterId: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            if (wordPackManager.isChapterCached(chapterId)) return@withContext true
            // Bundle-first: the whole-Quran word dataset ships in assets, so
            // seeding works fully offline; only a missing bundle chapter (or
            // persist failure) falls back to the API download.
            if (wordPackManager.seedChapterFromBundle(chapterId)) return@withContext true
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun getWordsForVerses(verseIds: List<Int>): Map<Int, List<WordEntity>> = withContext(Dispatchers.IO) {
        if (verseIds.isEmpty()) return@withContext emptyMap()
        val allWords = quranDao.getWordsForVerses(verseIds)
        allWords.groupBy { it.verseId }
    }

    // Direct chapter queries (non-Flow, for use from IO dispatchers)
    suspend fun getAllChaptersDirect(): List<ChapterEntity> = quranDao.getAllChaptersDirect()
    suspend fun getChapterById(chapterId: Int): ChapterEntity? = quranDao.getChapterById(chapterId)

    // Full-verse Tajweed must be ready before the reader publishes its first Success state.
    suspend fun getTajweedHtmlForChapter(chapterId: Int): TajweedResponse = withContext(Dispatchers.IO) {
        val bundled = loadOfflineTajweedFromAssets(chapterId)
        val cached = try {
            quranDao.getCacheEntry("tajweed_chapter_$chapterId")?.let {
                gson.fromJson(it.dataJson, TajweedResponse::class.java)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
        val rows = completeTajweedRows(chapterId, bundled.verses, cached?.verses.orEmpty())
        if (rows.isNotEmpty()) return@withContext TajweedResponse(rows)
        bundled
    }

    suspend fun getTajweedMapForVerses(verses: List<VerseEntity>): Map<String, String> = withContext(Dispatchers.IO) {
        val rows = verses.map { it.chapterId }.distinct().flatMap { getTajweedHtmlForChapter(it).verses }
        tajweedMapForKeys(verses.mapTo(hashSetOf()) { it.verseKey }, rows)
    }

    private suspend fun getBackendTajweed(chapterId: Int): TajweedResponse =
        com.nur.quran.data.api.rn.RnContent.tajweedFromVerses(
            rnApiClient.getVerses(chapterId, words = false, tajweed = true).verses
        ) ?: loadOfflineTajweedFromAssets(chapterId)

    // Tafsir — with offline asset fallback
    suspend fun getTafsirForChapter(tafsirId: Int, chapterId: Int): TafsirResponse = withContext(Dispatchers.IO) {
        val key = "tafsir_${tafsirId}_chapter_$chapterId"
        val cached = try {
            quranDao.getCacheEntry(key)?.let { gson.fromJson(it.dataJson, TafsirResponse::class.java) }?.tafsirs.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { emptyList() }
        loadTafsirOfflineFirst(
            chapterId = chapterId,
            cached = cached,
            bundled = loadOfflineTafsirFromAssets(chapterId).tafsirs,
            network = { rnApiClient.getTafsirByChapter(tafsirId, chapterId) },
            // Never save the bundled fallback under a different edition's cache key.
            persist = { quranDao.insertCacheEntry(ApiResponseCacheEntity(key, gson.toJson(it))) },
        )
    }

    // Footnote
    suspend fun getFootnote(footnoteId: String) = fetchWithOfflineCache("footnote_$footnoteId") {
        rnApiClient.getFootnote(footnoteId)
    }

    // Bookmarks
    fun getAllBookmarksFlow(): Flow<List<BookmarkEntity>> = quranDao.getAllBookmarks()

    fun getBookmarkedVerseKeysFlow(): Flow<List<String>> = quranDao.getBookmarkedVerseKeys()

    suspend fun addBookmark(bookmark: BookmarkEntity) = withContext(Dispatchers.IO) {
        quranDao.insertBookmark(bookmark)
    }

    suspend fun insertBookmark(bookmark: BookmarkEntity) = withContext(Dispatchers.IO) {
        quranDao.insertBookmark(bookmark)
    }

    suspend fun setSingleBookmark(bookmark: BookmarkEntity) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("library_sync", android.content.Context.MODE_PRIVATE)
        val removed = runCatching {
            val map = gson.fromJson<Map<String, Long>>(prefs.getString("bookmark_removals:${rnApiClient.storedUserId()}", "{}"), object : TypeToken<Map<String, Long>>() {}.type)
            map[bookmark.verseKey] ?: -1L
        }.getOrDefault(-1L)
        quranDao.upsertBookmarkByVerseKey(bookmark.copy(id = bookmark.verseKey.hashCode(),timestamp=maxOf(bookmark.timestamp,removed+1)))
    }

    suspend fun clearBookmarks() = withContext(Dispatchers.IO) {
        quranDao.deleteAllBookmarks()
    }

    suspend fun deleteBookmark(verseKey: String) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("library_sync", android.content.Context.MODE_PRIVATE)
        val key = "bookmark_removals:${rnApiClient.storedUserId()}"
        val removals: MutableMap<String, Long> = runCatching {
            gson.fromJson<MutableMap<String, Long>>(prefs.getString(key, "{}"), object : TypeToken<MutableMap<String, Long>>() {}.type)
        }.getOrDefault(mutableMapOf())
        removals[verseKey] = System.currentTimeMillis()
        check(prefs.edit().putString(key, gson.toJson(removals)).commit())
        quranDao.deleteBookmark(verseKey)
    }

    // Latest bookmark (for the Home bookmark card)
    fun getLatestBookmarkFlow(): Flow<BookmarkEntity?> = quranDao.getLatestBookmark()

    // Reading Sessions
    fun getReadingSessionsFlow(): Flow<List<ReadingSessionEntity>> = quranDao.getReadingSessions()

    suspend fun logReadingSession(durationSeconds: Int, type: String = "reading", chapterId: Int? = null) {
        // Web parity: drop sessions < 10s (Memorization.jsx unmount guard)
        if (!isLoggableReadingSession(durationSeconds.toLong())) return
        withContext(Dispatchers.IO) {
            // Web parity: UTC date key (toISOString().split('T')[0]), not device-local
            val today = utcDateKey()
            quranDao.insertReadingSession(
                ReadingSessionEntity(
                    date = today,
                    duration = durationSeconds.toLong(),
                    type = type,
                    chapterId = chapterId
                )
            )
            quranDao.pruneReadingSessions()  // Keep last 500
        }
    }

    // Recently Read
    fun getRecentlyReadFlow(): Flow<List<RecentlyReadEntity>> = quranDao.getRecentlyRead()

    /** Full history for the /recent page — the store caps history at 20 entries (web parity). */
    fun getRecentlyReadHistoryFlow(): Flow<List<RecentlyReadEntity>> = quranDao.getRecentlyReadHistory()

    suspend fun removeRecentlyRead(chapterId: Int) = withContext(Dispatchers.IO) {
        quranDao.deleteRecentlyReadByChapter(chapterId)
    }

    suspend fun clearRecentlyRead() = withContext(Dispatchers.IO) {
        quranDao.deleteAllRecentlyRead()
    }

    suspend fun getRecentlyReadForChapter(chapterId: Int): RecentlyReadEntity? = withContext(Dispatchers.IO) {
        quranDao.getRecentlyReadForChapter(chapterId)
    }

    suspend fun addRecentlyRead(
        chapterId: Int,
        chapterName: String,
        verseKey: String? = null,
        pageNumber: Int? = null,
        plannerId: String? = null,
        plannerDay: Int? = null
    ) {
        if (verseKey != null && verseKey.substringBefore(":").toIntOrNull() != chapterId) return
        withContext(Dispatchers.IO) {
            val readAt = System.currentTimeMillis()
            quranDao.upsertRecentlyRead(
                RecentlyReadEntity(
                    chapterId = chapterId,
                    chapterName = chapterName,
                    verseKey = verseKey,
                    timestamp = readAt,
                    pageNumber = pageNumber
                )
            )
            quranDao.pruneRecentlyRead()
            context.getSharedPreferences("ReaderResume", android.content.Context.MODE_PRIVATE)
                .edit().putString("plannerId", plannerId).putInt("plannerDay", plannerDay ?: 1).putLong("timestamp", readAt)
                .putInt("chapterId", chapterId).putString("chapterName", chapterName)
                .putInt("pageNumber", pageNumber ?: 0).apply()
        }
    }

    // Collections
    data class CollectionWithItems(
        val collection: CollectionEntity,
        val items: List<CollectionItemEntity>
    )

    fun getCollectionsFlow(): Flow<List<CollectionEntity>> = quranDao.getAllCollections()

    fun getAllCollectionItemsFlow(): Flow<List<CollectionItemEntity>> = quranDao.getAllCollectionItems()

    fun getCollectionsWithItemsFlow(): Flow<List<CollectionWithItems>> =
        combine(getCollectionsFlow(), getAllCollectionItemsFlow()) { collections, items ->
            collections.map { col ->
                CollectionWithItems(
                    collection = col,
                    items = items.filter { it.collectionId == col.id }
                )
            }
        }

    suspend fun addCollection(name: String): Long = withContext(Dispatchers.IO) {
        val id = System.currentTimeMillis()
        quranDao.insertCollection(CollectionEntity(id = id, name = name))
        id
    }

    suspend fun deleteCollection(collectionId: Long) = withContext(Dispatchers.IO) {
        quranDao.deleteCollection(collectionId)
    }

    suspend fun addToCollection(collectionId: Long, verseKey: String, chapterId: Int, surahName: String) =
        withContext(Dispatchers.IO) {
            quranDao.insertCollectionItem(
                CollectionItemEntity(
                    collectionId = collectionId,
                    verseKey = verseKey,
                    chapterId = chapterId,
                    surahName = surahName
                )
            )
        }

    suspend fun removeFromCollection(collectionId: Long, verseKey: String) = withContext(Dispatchers.IO) {
        quranDao.deleteCollectionItem(collectionId, verseKey)
    }

    // ── Planner ────────────────────────────────────────────────────────
    suspend fun getActivePlan(): com.nur.quran.data.planner.ReadingPlan? = withContext(Dispatchers.IO) {
        val entry = quranDao.getCacheEntry("planner_active_plan")
        if (entry != null && entry.dataJson.isNotBlank()) {
            try {
                com.nur.quran.data.planner.PlannerEngine.parseReadingPlan(entry.dataJson, gson)
            } catch (e: Exception) {
                null
            }
        } else null
    }

    suspend fun saveActivePlan(plan: com.nur.quran.data.planner.ReadingPlan?) = withContext(Dispatchers.IO) {
        if (plan != null) {
            val json = gson.toJson(plan)
            quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_active_plan", json))
        } else {
            quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_active_plan", ""))
        }
    }

    suspend fun getArchivedPlans(): List<com.nur.quran.data.planner.ReadingPlan> = withContext(Dispatchers.IO) {
        val entry = quranDao.getCacheEntry("planner_archived_plans")
        if (entry != null && entry.dataJson.isNotBlank()) {
            try {
                com.nur.quran.data.planner.PlannerEngine.parseReadingPlans(entry.dataJson, gson)
            } catch (e: Exception) {
                emptyList()
            }
        } else emptyList()
    }

    suspend fun saveArchivedPlans(plans: List<com.nur.quran.data.planner.ReadingPlan>) = withContext(Dispatchers.IO) {
        val json = gson.toJson(plans)
        quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_archived_plans", json))
    }

    fun observePlannerCache() = quranDao.observePlannerCache().distinctUntilChanged()

    suspend fun getPlannerCacheSnapshot() = quranDao.getPlannerCacheSnapshot()

    /** Parse one Room emission rather than combining reads from different sync transactions. */
    fun parsePlannerSelection(entries: List<ApiResponseCacheEntity>): Pair<List<com.nur.quran.data.planner.ReadingPlan>, String?> {
        val rows = entries.associateBy { it.key }
        val rawPlans = rows["planner_all_plans"]?.dataJson
        val plans = rawPlans?.takeIf { it.isNotBlank() }?.let {
            com.nur.quran.data.planner.PlannerEngine.parseReadingPlans(it, gson)
        }.orEmpty()
        val activeId = rows["planner_active_id"]?.dataJson?.takeIf { it.isNotBlank() }
        return plans to activeId
    }

    suspend fun getAllPlans(): List<com.nur.quran.data.planner.ReadingPlan> = withContext(Dispatchers.IO) {
        val entry = quranDao.getCacheEntry("planner_all_plans")
        if (entry != null && entry.dataJson.isNotBlank()) {
            try {
                com.nur.quran.data.planner.PlannerEngine.parseReadingPlans(entry.dataJson, gson)
            } catch (e: Exception) {
                emptyList()
            }
        } else emptyList()
    }

    suspend fun saveAllPlans(plans: List<com.nur.quran.data.planner.ReadingPlan>) = withContext(Dispatchers.IO) {
        val json = gson.toJson(plans)
        quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_all_plans", json))
    }

    /** Save canonical plans and selection together; observers must never see half an adjustment. */
    suspend fun savePlannerSelection(plans: List<com.nur.quran.data.planner.ReadingPlan>, activeId: String?) = withContext(Dispatchers.IO) {
        require(activeId == null || plans.any { it.id == activeId }) { "Active planner must belong to the saved plans" }
        quranDao.insertCacheEntries(listOf(
            ApiResponseCacheEntity("planner_all_plans", gson.toJson(plans)),
            ApiResponseCacheEntity("planner_active_id", activeId.orEmpty()),
            ApiResponseCacheEntity("planner_active_plan", ""),
        ))
    }

    suspend fun saveOutsidePlannerReading(plans: List<com.nur.quran.data.planner.ReadingPlan>,
        activeId: String, log: com.nur.quran.data.planner.PlannerOutsideReading) = withContext(Dispatchers.IO) {
        require(plans.any { it.id == activeId && log.id in it.outsideReadings }) { "plan_changed" }
        quranDao.saveOutsidePlannerReading(listOf(
            ApiResponseCacheEntity("planner_all_plans", gson.toJson(plans)),
            ApiResponseCacheEntity("planner_active_id", activeId),
            ApiResponseCacheEntity("planner_active_plan", "")
        ), ReadingSessionEntity(date = log.date, duration = log.totalSeconds, type = "reading", timestamp = log.createdAt))
    }

    suspend fun getActivePlannerId(): String? = withContext(Dispatchers.IO) {
        val entry = quranDao.getCacheEntry("planner_active_id")
        if (entry != null && entry.dataJson.isNotBlank()) {
            entry.dataJson
        } else null
    }

    suspend fun saveActivePlannerId(id: String?) = withContext(Dispatchers.IO) {
        if (id != null) {
            quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_active_id", id))
        } else {
            quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_active_id", ""))
        }
    }

    // ── Per-plan highlights (web: plannerBookmarks[planId], ISO createdAt) ─
    suspend fun getPlannerBookmarks(planId: String): List<com.nur.quran.data.planner.PlannerBookmark> =
        withContext(Dispatchers.IO) {
            val entry = quranDao.getCacheEntry("planner_bookmarks_$planId")
            if (entry != null && entry.dataJson.isNotBlank()) {
                try {
                    com.nur.quran.data.planner.PlannerWire.bookmarksFromJson(entry.dataJson)
                } catch (e: Exception) {
                    emptyList()
                }
            } else emptyList()
        }

    suspend fun savePlannerBookmarks(planId: String, items: List<com.nur.quran.data.planner.PlannerBookmark>) =
        withContext(Dispatchers.IO) {
            val json = com.nur.quran.data.planner.PlannerWire.bookmarksToJson(items)
            quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_bookmarks_$planId", json))
        }

    // ── Per-plan reflections (web: plannerReflections[planId][dayNumber]) ──
    suspend fun getPlannerReflections(planId: String): Map<Int, com.nur.quran.data.planner.PlannerReflection> =
        withContext(Dispatchers.IO) {
            val entry = quranDao.getCacheEntry("planner_reflections_$planId")
            if (entry != null && entry.dataJson.isNotBlank()) {
                try {
                    com.nur.quran.data.planner.PlannerWire.reflectionsFromJson(entry.dataJson)[planId] ?: emptyMap()
                } catch (e: Exception) {
                    emptyMap()
                }
            } else emptyMap()
        }

    suspend fun savePlannerReflections(
        planId: String,
        entries: Map<Int, com.nur.quran.data.planner.PlannerReflection>
    ) = withContext(Dispatchers.IO) {
        val json = com.nur.quran.data.planner.PlannerWire.reflectionsToJson(mapOf(planId to entries))
        quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_reflections_$planId", json))
    }

    /** Save the plan mirrors and keyed journal in one Room transaction, including archived runs. */
    suspend fun savePlannerJournal(
        plans: List<com.nur.quran.data.planner.ReadingPlan>, activeId: String?,
        archived: List<com.nur.quran.data.planner.ReadingPlan>, planId: String,
        entries: Map<Int, com.nur.quran.data.planner.PlannerReflection>
    ) = withContext(Dispatchers.IO) {
        require(activeId == null || plans.any { it.id == activeId })
        quranDao.insertCacheEntries(listOf(
            ApiResponseCacheEntity("planner_all_plans", gson.toJson(plans)),
            ApiResponseCacheEntity("planner_active_id", activeId.orEmpty()),
            ApiResponseCacheEntity("planner_active_plan", ""),
            ApiResponseCacheEntity("planner_archived_plans", gson.toJson(archived)),
            ApiResponseCacheEntity("planner_reflections_$planId", com.nur.quran.data.planner.PlannerWire.reflectionsToJson(mapOf(planId to entries)))
        ))
    }

    // ── Per-plan reading timers (web: plannerSessionTimers[planId][dayNumber])
    suspend fun getPlannerSessionTimers(planId: String): Map<Int, com.nur.quran.data.planner.PlannerSessionTimer> =
        withContext(Dispatchers.IO) {
            val entry = quranDao.getCacheEntry("planner_sessions_$planId")
            if (entry != null && entry.dataJson.isNotBlank()) {
                try {
                    com.nur.quran.data.planner.PlannerWire.sessionTimersFromJson(entry.dataJson)[planId] ?: emptyMap()
                } catch (e: Exception) {
                    emptyMap()
                }
            } else emptyMap()
        }

    suspend fun savePlannerSessionTimers(
        planId: String,
        timers: Map<Int, com.nur.quran.data.planner.PlannerSessionTimer>
    ) = withContext(Dispatchers.IO) {
        val json = com.nur.quran.data.planner.PlannerWire.sessionTimersToJson(mapOf(planId to timers))
        quranDao.insertCacheEntry(ApiResponseCacheEntity("planner_sessions_$planId", json))
    }
}
