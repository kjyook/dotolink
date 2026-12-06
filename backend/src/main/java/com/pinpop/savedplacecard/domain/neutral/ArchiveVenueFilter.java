package com.pinpop.savedplacecard.domain.neutral;

import java.text.Normalizer;
import java.util.List;

/** Request-only filters for the neutral Archive reader. */
public enum ArchiveVenueFilter {
    HOTEL, LEISURE;

    public static final String VERSION = "venue-v1";
    public static final List<String> HOTEL_LABELS = List.of("호텔", "관광호텔", "비즈니스호텔");
    public static final List<String> LEISURE_GROUPS = List.of("스포츠,오락", "여행,명소");
    // Same whitespace as NaverCategoryPolicy, supplied to the SQL token trim as well.
    public static final String TRIM_CHARACTERS =
            " \t\n\013\f\r\u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200A"
                    + "\u2028\u2029\u202F\u205F\u3000\uFEFF";

    public static ArchiveVenueFilter fromQuery(String category) {
        if (HOTEL.name().equals(category)) return HOTEL;
        if (LEISURE.name().equals(category)) return LEISURE;
        return null;
    }

    public boolean matches(String rawCategory) {
        if (rawCategory == null) return false;
        String last = "";
        boolean leisure = false;
        for (String part : Normalizer.normalize(rawCategory, Normalizer.Form.NFC).split(">", -1)) {
            String token = trim(part);
            if (!token.isEmpty()) last = token;
            leisure |= LEISURE_GROUPS.contains(token);
        }
        boolean hotel = HOTEL_LABELS.contains(last);
        return hotel != leisure && (hotel ? this == HOTEL : this == LEISURE);
    }

    private static String trim(String token) {
        int start = 0;
        int end = token.length();
        while (start < end && TRIM_CHARACTERS.indexOf(token.charAt(start)) >= 0) start++;
        while (end > start && TRIM_CHARACTERS.indexOf(token.charAt(end - 1)) >= 0) end--;
        return token.substring(start, end);
    }
}
