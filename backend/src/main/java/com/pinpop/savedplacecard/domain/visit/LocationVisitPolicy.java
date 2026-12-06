package com.pinpop.savedplacecard.domain.visit;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** Server-owned day and unrounded spherical distance. No provider or transport access. */
public final class LocationVisitPolicy {
    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private LocationVisitPolicy() { }
    public enum Rejection { LOCATION_STALE, LOCATION_INACCURATE, OUTSIDE_RADIUS }
    public static Rejection reject(BigDecimal latitude, BigDecimal longitude, BigDecimal accuracy,
                                   Instant capturedAt, Instant anchor, double destLatitude, double destLongitude) {
        Duration age = Duration.between(capturedAt, anchor);
        if (age.compareTo(Duration.ofSeconds(30)) > 0 || age.compareTo(Duration.ofSeconds(-5)) < 0)
            return Rejection.LOCATION_STALE;
        if (accuracy.compareTo(BigDecimal.valueOf(50)) > 0) return Rejection.LOCATION_INACCURATE;
        return distance(latitude.doubleValue(), longitude.doubleValue(), destLatitude, destLongitude) > 200
            ? Rejection.OUTSIDE_RADIUS : null;
    }
    public static double distance(double lat1, double lon1, double lat2, double lon2) {
        double lat = Math.toRadians(lat2-lat1), lon = Math.toRadians(lon2-lon1);
        double a = Math.sin(lat/2)*Math.sin(lat/2) + Math.cos(Math.toRadians(lat1))
            * Math.cos(Math.toRadians(lat2))*Math.sin(lon/2)*Math.sin(lon/2);
        return 6371008.8 * 2 * Math.asin(Math.sqrt(Math.max(0, Math.min(1, a))));
    }
    public static LocalDate day(Instant anchor) { return anchor.atZone(SEOUL).toLocalDate(); }
    public static Instant next(LocalDate day) { return day.plusDays(1).atStartOfDay(SEOUL).toInstant(); }
}
