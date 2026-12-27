package com.aliyun.autowonder.util;

import java.text.Normalizer;

/**
 * Recognizes whether free-form text mentions a designated phrase, ignoring case, full/half width,
 * whitespace and punctuation. Used to confirm that a later conversation turn recalls an earlier
 * phrase without demanding a byte-identical echo.
 */
public final class PhraseRecallUtil {

    private PhraseRecallUtil() {
    }

    /** True when {@code text} contains {@code phrase} after normalization; false for null/blank input. */
    public static boolean containsPhrase(String text, String phrase) {
        String needle = normalize(phrase);
        if (needle.isEmpty() || text == null) {
            return false;
        }
        return normalize(text).contains(needle);
    }

    /** Counts non-overlapping normalized occurrences of {@code phrase} inside {@code text}. */
    public static int countOccurrences(String text, String phrase) {
        String needle = normalize(phrase);
        if (needle.isEmpty() || text == null) {
            return 0;
        }
        String haystack = normalize(text);
        int count = 0;
        int from = 0;
        int index;
        while ((index = haystack.indexOf(needle, from)) >= 0) {
            count++;
            from = index + needle.length();
        }
        return count;
    }

    /** Keeps only letters and digits, applying NFKC width folding and lower-casing. */
    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String folded = Normalizer.normalize(value, Normalizer.Form.NFKC);
        StringBuilder builder = new StringBuilder(folded.length());
        folded.codePoints()
                .filter(Character::isLetterOrDigit)
                .forEach(cp -> builder.appendCodePoint(Character.toLowerCase(cp)));
        return builder.toString();
    }
}