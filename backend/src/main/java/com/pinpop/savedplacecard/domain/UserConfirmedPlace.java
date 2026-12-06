package com.pinpop.savedplacecard.domain;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Owner-provided personal data. Only name/address/category may enter the approved owner-private recommendation successor; note never does. */
public record UserConfirmedPlace(UUID draftId, String name, String address,
        String longitude, String latitude, String note) {
    public UserConfirmedPlace {
        if (draftId == null || draftId.version() != 4 || draftId.variant() != 2) throw invalid();
        name = text(name, 1024, false);
        address = text(address, 1024, false);
        if (note != null) {
            wellFormed(note, true);
            note = trim(note);
            note = note.isEmpty() ? null : text(note, 4096, true);
        }
        coordinate(longitude, 180); coordinate(latitude, 90);
    }
    public static String text(String value, int cap, boolean multiline) {
        if (value == null) throw invalid();
        wellFormed(value, multiline);
        String normalized = trim(value);
        if (normalized.isBlank() || normalized.getBytes(StandardCharsets.UTF_8).length > cap) throw invalid();
        return normalized;
    }
    private static String trim(String value) {
        return value.replaceAll("^[\\p{javaWhitespace}\\p{Zs}\\uFEFF]+|[\\p{javaWhitespace}\\p{Zs}\\uFEFF]+$", "");
    }
    private static void wellFormed(String value, boolean multiline) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) throw invalid();
            } else if (Character.isLowSurrogate(c) || Character.isISOControl(c) && !(multiline && c == '\n')) throw invalid();
        }
    }
    public static void coordinate(String value, int maximum) {
        if (value == null || !value.matches("-?(?:0|[1-9][0-9]{0,2})\\.[0-9]{15}")) throw invalid();
        BigDecimal parsed = new BigDecimal(value);
        if (parsed.abs().compareTo(BigDecimal.valueOf(maximum)) > 0 || parsed.signum() == 0 && value.startsWith("-")) throw invalid();
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid user-confirmed place"); }
    @Override public String toString() { return "UserConfirmedPlace[redacted]"; }
}
