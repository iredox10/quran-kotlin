package com.nur.quran.utils

import org.junit.Assert.*
import org.junit.Test

class TajweedMarkupParityTest {
    private val normal = "#222222"
    private fun colors(plain: String, html: String): List<String> {
        val segments = TajweedProcessor.getWordTajweedSegments(plain, html, normal)
        return plain.indices.map { p -> segments.first { p >= it.start && p < it.end }.colorHex }
    }
    @Test fun aTaggedMeemIsALetterAndMustNotBeDiscardedAsAPauseMark() {
        assertEquals(listOf("#169777", normal, "#FF7E1E"), colors("م ن", "<tajweed class='idgham_shafawi'>م</tajweed> <tajweed class='ghunnah'>ن</tajweed>"))
    }
    @Test fun pauseMarksArePreservedLikeTheWebSanitizer() {
        assertEquals("<tajweed class='ikhafa'>ۘ</tajweed>", TajweedProcessor.sanitizeTajweedHtml("<tajweed class='ikhafa'>ۘ</tajweed>"))
    }
    @Test fun aRuleOnOnlyTheVowelDoesNotDisappear() {
        assertEquals(listOf(normal, "#FF7E1E", normal), colors("نَّ", "ن<tajweed class='ghunnah'>ّ</tajweed>َ"))
    }
    @Test fun aVowelOutsideATagDoesNotInheritTheLetterColor() {
        assertEquals(listOf("#FF7E1E", normal, normal), colors("نَّ", "<tajweed class='ghunnah'>ن</tajweed>َّ"))
    }
    @Test fun adjacentMarksKeepTheirOwnRules() {
        assertEquals(listOf(normal, "#FF7E1E", "#537FFF"), colors("نَّ", "ن<tajweed class='ghunnah'>ّ</tajweed><tajweed class='madda_normal'>َ</tajweed>"))
    }
    @Test fun reorderedCombiningMarksStillRetainTheirMarkupRule() {
        assertEquals(listOf(normal, normal, "#FF7E1E"), colors("نَّ", "ن<tajweed class='ghunnah'>ّ</tajweed>َ"))
    }
    @Test fun letterAlignmentSurvivesAnExtraMarkWithoutShiftingLaterRules() {
        val result = colors("نَّ مْ", "نَّ <tajweed class='ghunnah'>مْ</tajweed>")
        assertEquals(listOf("#FF7E1E", "#FF7E1E"), result.takeLast(2))
    }
}
