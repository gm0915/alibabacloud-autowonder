package com.aliyun.autowonder.squad;

import net.sourceforge.pinyin4j.PinyinHelper;
import net.sourceforge.pinyin4j.format.HanyuPinyinCaseType;
import net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat;
import net.sourceforge.pinyin4j.format.HanyuPinyinToneType;
import net.sourceforge.pinyin4j.format.HanyuPinyinVCharType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Deterministic role codes and handoff instructions for the first-time squad planning canvas.
 * Pure functions with an injected existing-code set so the creation flow stays transactional.
 */
public final class SquadRoleCodes {
    static final int MAX_CODE_LENGTH = 64;
    static final String PREFIX_FALLBACK = "SQUAD";
    static final String SUFFIX_FALLBACK = "ROLE";
    static final String HANDOFF_STEP_NAME = "交接";
    private static final String HANDOFF_TO = "交接给";
    private static final String NOTE_SEPARATOR = "，";
    private static final HanyuPinyinOutputFormat PINYIN_FORMAT = createPinyinFormat();

    private SquadRoleCodes() {
    }

    public static String prefix(String squadName) {
        String name = squadName == null ? "" : squadName.strip();
        StringBuilder out = new StringBuilder();
        StringBuilder word = new StringBuilder();
        char previous = 0;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (isAsciiLetter(ch)) {
                if (Character.isUpperCase(ch) && !word.isEmpty() && Character.isLowerCase(previous)) {
                    appendInitial(out, word);
                }
                word.append(ch);
            } else if (isHan(ch)) {
                appendInitial(out, word);
                out.append(pinyinInitial(ch));
            } else {
                appendInitial(out, word);
            }
            previous = ch;
        }
        appendInitial(out, word);
        return out.length() == 0 ? PREFIX_FALLBACK : out.toString();
    }

    public static String suffix(String roleName) {
        String name = roleName == null ? "" : roleName.strip();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (isAsciiLetter(ch) || isAsciiDigit(ch)) {
                out.append(Character.toUpperCase(ch));
            } else if (isHan(ch)) {
                out.append(pinyinInitial(ch));
            }
        }
        return out.length() == 0 ? SUFFIX_FALLBACK : out.toString();
    }

    public static List<String> assignCodes(String squadName, List<String> roleNames, Set<String> existingCodes) {
        String prefix = prefix(squadName);
        Set<String> used = new HashSet<>();
        if (existingCodes != null) {
            for (String code : existingCodes) {
                if (code != null) used.add(code);
            }
        }
        List<String> codes = new ArrayList<>(roleNames.size());
        for (String roleName : roleNames) {
            String suffix = suffix(roleName);
            String code = compose(prefix, suffix, "");
            int next = 2;
            while (used.contains(code)) {
                code = compose(prefix, suffix, String.valueOf(next++));
            }
            used.add(code);
            codes.add(code);
        }
        return codes;
    }

    public static String handoffText(List<InitialPlanService.Edge> edges, int roleIndex,
                                     List<String> roleNames, List<String> roleCodes) {
        if (edges == null) return null;
        StringBuilder out = new StringBuilder();
        for (InitialPlanService.Edge edge : edges) {
            if (edge == null || edge.from() == null || edge.from() != roleIndex) continue;
            int to = edge.to();
            String targetName = roleNames.get(to).strip();
            String targetCode = roleCodes.get(to);
            String note = cleanNote(edge.note());
            if (out.length() > 0) out.append('\n');
            if (!note.isEmpty()) out.append(note).append(NOTE_SEPARATOR);
            out.append(HANDOFF_TO).append(targetCode).append('(').append(targetName).append(')');
        }
        return out.length() == 0 ? null : out.toString();
    }

    static String cleanNote(String note) {
        if (note == null) return "";
        int start = 0;
        int end = note.length();
        while (start < end && Character.isWhitespace(note.charAt(start))) start++;
        while (end > start && (Character.isWhitespace(note.charAt(end - 1)) || isTrailingPunctuation(note.charAt(end - 1)))) {
            end--;
        }
        return note.substring(start, end);
    }

    private static String compose(String prefix, String suffix, String numeric) {
        String head = prefix + "_";
        if (head.length() >= MAX_CODE_LENGTH) {
            String base = (head + suffix).substring(0, MAX_CODE_LENGTH);
            if (numeric.isEmpty()) return base;
            return base.substring(0, MAX_CODE_LENGTH - numeric.length()) + numeric;
        }
        int room = MAX_CODE_LENGTH - head.length();
        if (numeric.length() >= room) {
            String base = (head + suffix).substring(0, MAX_CODE_LENGTH);
            return base.substring(0, MAX_CODE_LENGTH - numeric.length()) + numeric;
        }
        int keep = Math.min(suffix.length(), room - numeric.length());
        return head + suffix.substring(0, keep) + numeric;
    }

    private static void appendInitial(StringBuilder out, StringBuilder word) {
        if (!word.isEmpty()) {
            out.append(Character.toUpperCase(word.charAt(0)));
            word.setLength(0);
        }
    }

    private static boolean isAsciiLetter(char ch) {
        return (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z');
    }

    private static boolean isAsciiDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }

    private static boolean isHan(char ch) {
        return Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN;
    }

    private static boolean isTrailingPunctuation(char ch) {
        return switch (ch) {
            case '，', ',', '。', '.', '；', ';', '：', ':', '！', '!', '？', '?', '、' -> true;
            default -> false;
        };
    }

    private static String pinyinInitial(char ch) {
        try {
            String[] readings = PinyinHelper.toHanyuPinyinStringArray(ch, PINYIN_FORMAT);
            if (readings != null && readings.length > 0 && readings[0] != null && !readings[0].isEmpty()) {
                return String.valueOf(Character.toUpperCase(readings[0].charAt(0)));
            }
        } catch (Exception ignored) {
            // Fall through to the placeholder initial below.
        }
        return "X";
    }

    private static HanyuPinyinOutputFormat createPinyinFormat() {
        HanyuPinyinOutputFormat format = new HanyuPinyinOutputFormat();
        format.setCaseType(HanyuPinyinCaseType.UPPERCASE);
        format.setToneType(HanyuPinyinToneType.WITHOUT_TONE);
        format.setVCharType(HanyuPinyinVCharType.WITH_V);
        return format;
    }
}
