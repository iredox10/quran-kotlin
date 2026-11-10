package com.nur.quran.utils

import com.nur.quran.ui.components.TajweedSegment
import java.util.regex.Pattern

object TajweedProcessor {

    val TAJWEED_COLORS = mapOf(
        "ham_wasl" to "#AAAAAA",
        "laam_shamsiyah" to "#AAAAAA",
        "madda_normal" to "#537FFF",
        "madda_permissible" to "#4050FF",
        "madda_obligatory" to "#000FB5",
        "madda_necessary" to "#2142c7",
        "qalaqah" to "#DD0008",
        "qalpiala" to "#DD0008",
        "ikhafa_shafawi" to "#D500B7",
        "ikhfa_shafawi" to "#D500B7",
        "ikhafa" to "#26BFFD",
        "ikhfa" to "#26BFFD",
        "idgham_shafawi" to "#169777",
        "idghaam_shafawi" to "#169777",
        "idgham_ghunnah" to "#169200",
        "idghaam_ghunnah" to "#169200",
        "idgham_wo_ghunnah" to "#169200",
        "idghaam_no_ghunnah" to "#169200",
        "idgham_mutajanisayn" to "#A1A1A1",
        "idghaam_mutajanisayn" to "#A1A1A1",
        "idgham_mutaqaribayn" to "#A1A1A1",
        "idghaam_mutaqaribayn" to "#A1A1A1",
        "iqlab" to "#26BFFD",
        "ghunnah" to "#FF7E1E",
        "slnt" to "#AAAAAA",
        "silent" to "#AAAAAA"
    )

    fun extractTajweedRuleAndColor(wordTajweedHtml: String?): Pair<String?, String?> {
        if (wordTajweedHtml.isNullOrBlank()) return Pair(null, null)
        val pattern = Pattern.compile("<tajweed\\s+class=['\"]?([^'\"\\s>]+)['\"]?>")
        val matcher = pattern.matcher(wordTajweedHtml)
        while (matcher.find()) {
            val ruleClass = matcher.group(1)
            if (!ruleClass.isNullOrBlank() && ruleClass != "end") {
                val colorHex = TAJWEED_COLORS[ruleClass]
                if (colorHex != null) {
                    return Pair(ruleClass, colorHex)
                }
            }
        }
        return Pair(null, null)
    }

    fun sanitizeTajweedHtml(html: String?): String {
        if (html.isNullOrEmpty()) return ""
        var cleaned = html
            .replace("\u0672", "\u0670")
            .replace("\u25cc", "")
            .replace("<rule ", "<tajweed ")
            .replace("</rule>", "</tajweed>")
            .replace("<(span|tajweed|rule)\\s+class=['\"]?end['\"]?>.*?</(span|tajweed|rule)>".toRegex(), "")
        return cleaned
    }

    fun parseTajweedHtml(html: String?): List<RawSegment> {
        if (html.isNullOrEmpty()) return emptyList()
        val sanitized = sanitizeTajweedHtml(html)
        val rawSegments = mutableListOf<RawSegment>()

        val pattern = Pattern.compile("<tajweed\\s+class=['\"]?([^'\"\\s>]+)['\"]?>(.*?)</tajweed>")
        val matcher = pattern.matcher(sanitized)

        var lastIndex = 0
        val matches = mutableListOf<TagMatch>()

        while (matcher.find()) {
            matches.add(TagMatch(matcher.start(), matcher.end(), matcher.group(2) ?: "", matcher.group(1) ?: ""))
        }

        for (tag in matches) {
            if (tag.start > lastIndex) {
                val rawText = sanitized.substring(lastIndex, tag.start)
                val cleanText = rawText.replace("<[^>]+>".toRegex(), "")
                if (cleanText.isNotEmpty()) {
                    rawSegments.add(RawSegment(cleanText, null))
                }
            }
            rawSegments.add(RawSegment(tag.text, tag.className))
            lastIndex = tag.end
        }

        if (lastIndex < sanitized.length) {
            val rawText = sanitized.substring(lastIndex)
            val cleanText = rawText.replace("<[^>]+>".toRegex(), "")
            if (cleanText.isNotEmpty()) {
                rawSegments.add(RawSegment(cleanText, null))
            }
        }

        return rawSegments
    }

    /**
     * Drop whitespace that separates a Quranic combining mark from its base.
     *
     * api.quran.com word texts carry pause/waqf marks AFTER a space inside the
     * word text ("رَّبِّهِمْ ۖ" = "...مْ" + U+0020 + U+06D6). Per-word display
     * runs isolate such a mark, the shaper has no base in the same cluster and
     * renders the mark's dotted-circle placeholder (U+25CC) — the "dotted
     * circles with signs" artifact. Folding the separator glues the mark to the
     * word's last glyph; the word-join itself renders the spacing space.
     *
     * The class covers the Mn/Lm Quranic sign repertoire (pause marks, small
     * letters, saktah/imalah/ishmam, superscript alef, ordinary vowel strays in
     * the Indopak script). Standalone base glyphs are deliberately excluded:
     * U+06DD end frame (Cf), U+06DE rub-el-hizb medallion (So), U+06E9 place
     * of sajdah (So) — they render on their own dotted-circle-free and keep
     * their spacing; folding U+06DD would glue the numbered medallion frame
     * onto the last letter.
     */
    private val WAQF_MARK_SEPARATOR_REGEX = Regex(
        "[ \t\u00a0\u2000-\u200a\u200b\u2028\u2029\u3000]+([\u0610-\u061a\u064b-\u065f\u0670\u06d6-\u06dc\u06df-\u06e8\u06ea-\u06ed])"
    )

    fun foldWaqfMarkSeparator(text: String): String =
        text.replace(WAQF_MARK_SEPARATOR_REGEX) { it.groupValues[1] }

    fun stripDiacritics(text: String): String {
        // NOTE: also strips justification/format chars (tatweel U+0640, ZWSP/ZWNJ/ZWJ/LRM/RLM
        // U+200B-U+200F, ZWNBSP U+FEFF). The API tajweed html contains these (ZWNJ, kashida)
        // where the word texts don't; leaving them breaks the plain<->tajweed index
        // alignment below (lengths diverge and every later char mis-maps by the delta).
        return text.replace("[\u064B-\u065F\u0670\u06D6-\u06DC\u06DF-\u06E8\u06EA-\u06ED\u0640\u200B-\u200F\uFEFF]".toRegex(), "")
    }

    /**
     * Canonical base form for alignment only (display text is untouched).
     * Folds known orthographic variants between the verses endpoint (word texts)
     * and the uthmani_tajweed endpoint: ALEF MAKSURA (U+0649) and DOTLESS BEH
     * (U+0683, QPC spelling e.g. ٱلتورٮة) both map to YEH (U+064A).
     */
    fun alignmentBase(text: String): String {
        return stripDiacritics(text)
            .replace('\u0649', '\u064A')
            .replace('\u0683', '\u064A')
    }

    /**
     * Greedy windowed alignment of [plainBase] onto [tajweedBase].
     * Returns for each plain index the tajweed index, or -1 when the plain char
     * has no counterpart (e.g. the ۞ rub-el-hizb sign present in word texts but
     * absent from tajweed html). Tolerates substitutions and ±N gaps so one
     * stray char can't shift every later mapping (which previously split the
     * ayah-end digits into different colors and rendered TWO medallions).
     */
    fun alignBases(plainBase: String, tajweedBase: String, window: Int = 8): IntArray {
        val map = IntArray(plainBase.length) { -1 }
        var i = 0
        var j = 0
        while (i < plainBase.length && j < tajweedBase.length) {
            if (plainBase[i] == tajweedBase[j]) {
                map[i] = j
                i++
                j++
                continue
            }
            var synced = false
            for (k in 1..window) {
                if (j + k < tajweedBase.length && plainBase[i] == tajweedBase[j + k]) {
                    // Extra chars on the tajweed side (ZWNJ/tatweel remnants): skip them.
                    j += k
                    map[i] = j
                    i++
                    j++
                    synced = true
                    break
                }
                if (i + k < plainBase.length && plainBase[i + k] == tajweedBase[j]) {
                    // Extra chars on the plain side (e.g. ۞): leave them unmapped.
                    repeat(k) { map[i++] = -1 }
                    if (i < plainBase.length && j < tajweedBase.length) {
                        map[i] = j
                        i++
                        j++
                    }
                    synced = true
                    break
                }
            }
            if (!synced) {
                // Substitution (e.g. orthographic variant): pair positionally.
                map[i] = j
                i++
                j++
            }
        }
        return map
    }

    fun getWordTajweedSegments(
        plainText: String,
        tajweedHtml: String,
        defaultColor: String
    ): List<TajweedSegment> {
        if (plainText.isEmpty() || tajweedHtml.isEmpty()) return emptyList()

        // Fold space-separated marks on BOTH sides so the markup baseline and
        // the plain baseline stay index-aligned (folded inputs are idempotent).
        val plain = foldWaqfMarkSeparator(plainText)
        val segs = parseTajweedHtml(foldWaqfMarkSeparator(tajweedHtml))
        if (segs.isEmpty()) return emptyList()

        val plainBase = alignmentBase(plain)
        val tajweedBase = alignmentBase(segs.joinToString("") { it.text })

        if (plainBase.isEmpty() || tajweedBase.isEmpty()) return emptyList()

        // Plain-text char -> plain-base index (normalization is 1:1, only
        // stripped chars collapse onto the previous base index).
        val plainCharToBaseIdx = IntArray(plain.length)
        var baseIdx = 0
        for (i in plain.indices) {
            val ch = plain[i].toString()
            val stripped = stripDiacritics(ch)
            if (stripped.isNotEmpty()) {
                plainCharToBaseIdx[i] = baseIdx
                baseIdx++
            } else {
                plainCharToBaseIdx[i] = maxOf(0, baseIdx - 1)
            }
        }

        val tajweedBaseToSeg = mutableListOf<TajweedBaseMapping>()
        for (si in segs.indices) {
            val seg = segs[si]
            val segBase = alignmentBase(seg.text)
            val color = if (seg.className != null) (TAJWEED_COLORS[seg.className] ?: defaultColor) else defaultColor
            for (j in segBase.indices) {
                tajweedBaseToSeg.add(TajweedBaseMapping(si, color))
            }
        }

        // Robust base alignment: the two endpoints disagree on isolated chars
        // (ZWNJ/tatweel/orthography), so naive index pairing shifts every
        // later char. Align instead; unmapped plain chars keep default color.
        val baseAlignment = alignBases(plainBase, tajweedBase)

        val charColors = Array(plain.length) { defaultColor }
        for (i in plain.indices) {
            val pBase = plainCharToBaseIdx[i]
            val tBase = baseAlignment.getOrElse(pBase) { -1 }
            if (tBase >= 0 && tBase < tajweedBaseToSeg.size) {
                charColors[i] = tajweedBaseToSeg[tBase].color
            } else {
                charColors[i] = defaultColor
            }
        }

        val charRules = Array<String?>(plain.length) { null }
        for (i in plain.indices) {
            val pBase = plainCharToBaseIdx[i]
            val tBase = baseAlignment.getOrElse(pBase) { -1 }
            if (tBase >= 0 && tBase < tajweedBaseToSeg.size) {
                val segIdx = tajweedBaseToSeg[tBase].segIdx
                charRules[i] = segs[segIdx].className
            }
        }

        val source = segs.joinToString("") { it.text }
        val sourceSegment = segs.flatMapIndexed { index, segment -> List(segment.text.length) { index } }
        val sourceBases = source.indices.filter { stripDiacritics(source[it].toString()).isNotEmpty() }
        val plainBases = plain.indices.filter { stripDiacritics(plain[it].toString()).isNotEmpty() }
        for (base in plainBases.indices) {
            val targetBase = baseAlignment.getOrElse(base) { -1 }
            if (targetBase !in sourceBases.indices) continue
            val pStart = plainBases[base]
            val pEnd = plainBases.getOrNull(base + 1) ?: plain.length
            val tStart = sourceBases[targetBase]
            val tEnd = sourceBases.getOrNull(targetBase + 1) ?: source.length
            val used = mutableSetOf(tStart)
            for (p in pStart until pEnd) {
                val sourceIndex = if (p == pStart) tStart else {
                    val found = (tStart + 1 until tEnd).firstOrNull { it !in used && source[it] == plain[p] }
                    if (found != null) used.add(found)
                    found
                }
                if (sourceIndex != null) {
                    val segment = segs[sourceSegment[sourceIndex]]
                    charRules[p] = segment.className
                    charColors[p] = TAJWEED_COLORS[segment.className] ?: defaultColor
                }
            }
        }

        val result = mutableListOf<TajweedSegment>()
        var segStart = 0
        for (i in 1..charColors.size) {
            if (i == charColors.size || charColors[i] != charColors[segStart] || charRules[i] != charRules[segStart]) {
                result.add(
                    TajweedSegment(
                        start = segStart,
                        end = i,
                        colorHex = charColors[segStart],
                        ruleClass = charRules[segStart]
                    )
                )
                segStart = i
            }
        }

        return result
    }

    fun splitTajweedHtmlIntoWords(tajweedHtml: String): List<String> {
        val tokens = mutableListOf<String>()
        val matcher = Pattern.compile("<[^>]+>|[^<\\s]+|\\s+").matcher(tajweedHtml)
        while (matcher.find()) {
            tokens.add(matcher.group())
        }

        val words = mutableListOf<StringBuilder>()
        words.add(StringBuilder())
        val activeTags = mutableListOf<String>()

        for (token in tokens) {
            if (token.startsWith("<") && token.endsWith(">")) {
                if (token.startsWith("</")) {
                    if (activeTags.isNotEmpty()) activeTags.removeAt(activeTags.lastIndex)
                    words.last().append(token)
                } else {
                    activeTags.add(token)
                    words.last().append(token)
                }
            } else if (token.trim().isEmpty()) {
                for (tag in activeTags.asReversed()) {
                    val tagName = tag.substring(1).split(" ", ">")[0]
                    words.last().append("</$tagName>")
                }
                words.add(StringBuilder())
                for (tag in activeTags) {
                    words.last().append(tag)
                }
            } else {
                words.last().append(token)
            }
        }

        for (tag in activeTags.asReversed()) {
            val tagName = tag.substring(1).split(" ", ">")[0]
            if (!words.last().toString().endsWith("</$tagName>")) {
                words.last().append("</$tagName>")
            }
        }

        return words.map { it.toString().trim() }.filter { it.isNotEmpty() }
    }

    data class RawSegment(val text: String, val className: String?)
    private data class TagMatch(val start: Int, val end: Int, val text: String, val className: String)
    private data class TajweedBaseMapping(val segIdx: Int, val color: String)
}
