package com.aliyun.autowonder.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhraseRecallUtilTest {

    @Test
    void containsPhraseMatchesExactText() {
        assertTrue(PhraseRecallUtil.containsPhrase("专用短语是琥珀色-73-夜鹭-4107。", "琥珀色-73-夜鹭-4107"));
    }

    @Test
    void containsPhraseIgnoresCaseWidthWhitespaceAndPunctuation() {
        assertTrue(PhraseRecallUtil.containsPhrase(
                "the code word is  ＡＭＢＥＲ-７３-\nＨＥＲＯＮ-４１０７!",
                "amber 73 heron 4107"));
    }

    @Test
    void containsPhraseReturnsFalseWhenAbsent() {
        assertFalse(PhraseRecallUtil.containsPhrase("完全无关的一句话", "琥珀色-73-夜鹭-4107"));
    }

    @Test
    void containsPhraseReturnsFalseForNullText() {
        assertFalse(PhraseRecallUtil.containsPhrase(null, "琥珀色-73-夜鹭-4107"));
    }

    @Test
    void containsPhraseReturnsFalseForNullPhrase() {
        assertFalse(PhraseRecallUtil.containsPhrase("任何文本", null));
    }

    @Test
    void containsPhraseReturnsFalseForPhraseWithoutLettersOrDigits() {
        assertFalse(PhraseRecallUtil.containsPhrase("琥珀色-73-夜鹭-4107", "—— …!"));
    }

    @Test
    void countOccurrencesCountsNonOverlappingMatches() {
        assertEquals(2, PhraseRecallUtil.countOccurrences(
                "琥珀色-73-夜鹭-4107 复述一次：琥珀色 73 夜鹭 4107", "琥珀色-73-夜鹭-4107"));
    }

    @Test
    void countOccurrencesReturnsZeroWhenAbsent() {
        assertEquals(0, PhraseRecallUtil.countOccurrences("完全无关的一句话", "琥珀色-73-夜鹭-4107"));
    }

    @Test
    void countOccurrencesReturnsZeroForNullText() {
        assertEquals(0, PhraseRecallUtil.countOccurrences(null, "短语"));
    }

    @Test
    void countOccurrencesReturnsZeroForNullPhrase() {
        assertEquals(0, PhraseRecallUtil.countOccurrences("任何文本", null));
    }

    @Test
    void countOccurrencesReturnsZeroForPhraseWithoutLettersOrDigits() {
        assertEquals(0, PhraseRecallUtil.countOccurrences("任何文本", " - "));
    }

    @Test
    void normalizeKeepsOnlyLettersAndDigits() {
        assertEquals("amber73heron4107", PhraseRecallUtil.normalize(" Amber-73 / Heron_4107 "));
    }

    @Test
    void normalizeReturnsEmptyForNull() {
        assertEquals("", PhraseRecallUtil.normalize(null));
    }
}