package com.nur.quran

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nur.quran.ui.components.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WordActionPreferenceTest {
    @Test fun translationWorksOnColoredWordsWithoutOpeningTheRule() {
        var words = 0; var rules = 0
        val text = buildTajweedSpannable("نم من", listOf(0..2 to 0, 3..5 to 1),
            listOf(TajweedSegment(0, 1, "#FF7E1E", "ghunnah")), true, "translation", { words++ }, { rules++ })
        text.getSpans(0, 1, TajweedTapTarget::class.java).forEach { it.onClick() }
        assertEquals(1, words); assertEquals(0, rules)
    }
    @Test fun tajweedModeDoesNotOpenWordTranslation() {
        var words = 0; var rules = 0
        val text = buildTajweedSpannable("نم من", listOf(0..2 to 0, 3..5 to 1),
            listOf(TajweedSegment(0, 1, "#FF7E1E", "ghunnah")), true, "tajweed", { words++ }, { rules++ })
        text.getSpans(0, text.length, TajweedTapTarget::class.java).forEach { it.onClick() }
        assertEquals(0, words); assertEquals(1, rules)
    }
    @Test fun noneAndNoninteractiveTextHaveNoTapTargets() {
        for ((interactive, action) in listOf(true to "none", false to "translation", false to "tajweed")) {
            val text = buildTajweedSpannable("نم", listOf(0..2 to 0),
                listOf(TajweedSegment(0, 1, "#FF7E1E", "ghunnah")), interactive, action, { error("word") }, { error("rule") })
            assertTrue(text.getSpans(0, text.length, TajweedTapTarget::class.java).isEmpty())
        }
    }
}
