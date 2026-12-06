package com.pinpop.community.domain;

import java.text.Normalizer;

/**
 * R4 body rules: NFC, trimmed, no control characters except {@code \n}, bounded code points and line breaks. Links are
 * plain text. Returns null when the text violates the rules.
 */
public final class CommunityText {
    public static final int POST_MAX = 1000;
    public static final int POST_LINE_BREAKS = 30;
    public static final int COMMENT_MAX = 300;
    public static final int COMMENT_LINE_BREAKS = 10;
    public static final int PREVIEW = 200;

    private CommunityText() {}

    public static String post(String raw) { return normalize(raw, POST_MAX, POST_LINE_BREAKS); }

    public static String comment(String raw) { return normalize(raw, COMMENT_MAX, COMMENT_LINE_BREAKS); }

    /** First {@link #PREVIEW} code points; never splits a surrogate pair. */
    public static String preview(String body) {
        if (body.codePointCount(0, body.length()) <= PREVIEW) return body;
        return body.substring(0, body.offsetByCodePoints(0, PREVIEW));
    }

    public static boolean truncated(String body) { return body.codePointCount(0, body.length()) > PREVIEW; }

    private static String normalize(String raw, int max, int lineBreaks) {
        if (raw == null) return null;
        String text = Normalizer.normalize(raw.replace("\r\n", "\n"), Normalizer.Form.NFC).strip();
        int count = 0;
        int breaks = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (cp == '\n') breaks++;
            else if (Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE || cp == 0xFEFF) return null;
            count++;
            i += Character.charCount(cp);
        }
        if (count < 1 || count > max || breaks > lineBreaks) return null;
        return text;
    }
}
