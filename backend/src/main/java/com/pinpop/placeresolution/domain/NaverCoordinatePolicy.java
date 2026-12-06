package com.pinpop.placeresolution.domain;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

/** One-time normalization of a provider pair; unavailable coordinates never erase a place. */
public final class NaverCoordinatePolicy {
    private NaverCoordinatePolicy() {}
    public enum Encoding { DECIMAL_DEGREES, SCALED_1E7_COMPAT }
    public enum Outcome { AVAILABLE, COORDINATE_MISSING, COORDINATE_FORMAT_INVALID, COORDINATE_OUT_OF_RANGE }
    public record Pair(BigDecimal longitude, BigDecimal latitude) {
        public Pair {
            longitude = longitude.stripTrailingZeros();
            latitude = latitude.stripTrailingZeros();
            if (!domestic(longitude, latitude) || longitude.scale() > 15 || latitude.scale() > 15) {
                throw new IllegalArgumentException("invalid canonical coordinate pair");
            }
        }
        public String longitudeText() { return longitude.toPlainString(); }
        public String latitudeText() { return latitude.toPlainString(); }
    }
    public record Result(Pair pair, Encoding encoding, Outcome outcome) {
        public Result {
            if (outcome == null || (outcome == Outcome.AVAILABLE) != (pair != null && encoding != null)
                    || (outcome != Outcome.AVAILABLE && (pair != null || encoding != null))) {
                throw new IllegalArgumentException("invalid coordinate outcome");
            }
        }
    }
    public static Result local(Object longitude, Object latitude) { return normalize(longitude, latitude, true); }
    public static Result decimalDegrees(Object longitude, Object latitude) { return normalize(longitude, latitude, false); }

    private static Result normalize(Object rawLongitude, Object rawLatitude, boolean allowScale) {
        if (missing(rawLongitude) || missing(rawLatitude)) return unavailable(Outcome.COORDINATE_MISSING);
        String longitude = lexeme(rawLongitude), latitude = lexeme(rawLatitude);
        if (longitude == null || latitude == null) return unavailable(Outcome.COORDINATE_FORMAT_INVALID);
        BigDecimal x = new BigDecimal(longitude).stripTrailingZeros();
        BigDecimal y = new BigDecimal(latitude).stripTrailingZeros();
        if (x.scale() > 15 || y.scale() > 15) return unavailable(Outcome.COORDINATE_FORMAT_INVALID);
        if (domestic(x, y)) return new Result(new Pair(x, y), Encoding.DECIMAL_DEGREES, Outcome.AVAILABLE);
        if (allowScale && longitude.matches("[+-]?[0-9]+") && latitude.matches("[+-]?[0-9]+")) {
            BigDecimal scaledX = x.movePointLeft(7), scaledY = y.movePointLeft(7);
            if (domestic(scaledX, scaledY)) return new Result(new Pair(scaledX, scaledY), Encoding.SCALED_1E7_COMPAT, Outcome.AVAILABLE);
        }
        return unavailable(Outcome.COORDINATE_OUT_OF_RANGE);
    }
    private static String lexeme(Object value) {
        if (!(value instanceof String text)) return null;
        text = text.trim();
        return text.getBytes(StandardCharsets.UTF_8).length <= 64 && text.matches("[+-]?[0-9]+(?:\\.[0-9]+)?") ? text : null;
    }
    private static boolean missing(Object value) { return value == null || value instanceof String text && text.trim().isEmpty(); }
    private static Result unavailable(Outcome outcome) { return new Result(null, null, outcome); }
    private static boolean domestic(BigDecimal longitude, BigDecimal latitude) {
        return longitude.compareTo(BigDecimal.valueOf(124)) >= 0 && longitude.compareTo(BigDecimal.valueOf(132)) <= 0
                && latitude.compareTo(BigDecimal.valueOf(33)) >= 0 && latitude.compareTo(BigDecimal.valueOf(39)) <= 0;
    }
}
