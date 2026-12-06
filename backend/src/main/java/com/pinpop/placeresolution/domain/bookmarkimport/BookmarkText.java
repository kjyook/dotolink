package com.pinpop.placeresolution.domain.bookmarkimport;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;

/** Plain text only. JSON is decoded by the adapter once; never HTML-unescape a projection. */
public final class BookmarkText {
    private BookmarkText() { }
    public static String normalize(String value) {
        return value == null ? null : Normalizer.normalize(value, Normalizer.Form.NFC)
                .replaceAll("[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+", " ").strip();
    }
    public static String bounded(String value, int bytes) {
        if (value == null || value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length > bytes)
            throw new IllegalArgumentException("invalid bookmark text");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i)))
                    throw new IllegalArgumentException("invalid bookmark text");
            } else if (Character.isLowSurrogate(c) || Character.isISOControl(c))
                throw new IllegalArgumentException("invalid bookmark text");
        }
        return value;
    }
}
