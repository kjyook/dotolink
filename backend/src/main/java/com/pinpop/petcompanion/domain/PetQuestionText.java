package com.pinpop.petcompanion.domain;

import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

/** Java mirror of {@code normalizePetQuestion}: NFC, White_Space runs to one space, trim, reject Cc/Cf, 1–200 code points. */
public final class PetQuestionText {
    public static final int MAX_CODE_POINTS = 200;
    public static final int MAX_UTF16_UNITS = 2 * MAX_CODE_POINTS;
    private static final Pattern WHITE_SPACE_RUN = Pattern.compile("\\p{IsWhite_Space}+");
    private static final Pattern CONTROL_OR_FORMAT = Pattern.compile("[\\p{Cc}\\p{Cf}]");

    private PetQuestionText() { }

    public static Optional<String> normalize(String text) {
        if (text == null || hasLoneSurrogate(text)) return Optional.empty();
        String collapsed = WHITE_SPACE_RUN.matcher(Normalizer.normalize(text, Normalizer.Form.NFC)).replaceAll(" ");
        int start = 0;
        int end = collapsed.length();
        while (start < end && collapsed.charAt(start) == ' ') start++;
        while (end > start && collapsed.charAt(end - 1) == ' ') end--;
        String trimmed = collapsed.substring(start, end);
        if (CONTROL_OR_FORMAT.matcher(trimmed).find()) return Optional.empty();
        int codePoints = trimmed.codePointCount(0, trimmed.length());
        return codePoints >= 1 && codePoints <= MAX_CODE_POINTS ? Optional.of(trimmed) : Optional.empty();
    }

    private static boolean hasLoneSurrogate(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) return true;
                i++;
            } else if (Character.isLowSurrogate(c)) return true;
        }
        return false;
    }
}
