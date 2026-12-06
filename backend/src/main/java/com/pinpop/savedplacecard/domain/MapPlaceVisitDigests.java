package com.pinpop.savedplacecard.domain;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeFormatterBuilder;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests;

/** Pure successor framing; W2 producers consume the same synthetic golden contract. */
public final class MapPlaceVisitDigests {
    private static final int MAX_PLAIN_DECIMAL_CHARS = 1024;
    private MapPlaceVisitDigests() { }
    public static byte[] mapSave(UUID owner, String resultId, String proof) {
        Objects.requireNonNull(owner); Objects.requireNonNull(proof);
        if (proof.isEmpty() || proof.getBytes(StandardCharsets.UTF_8).length>32768
            || resultId==null || !resultId.matches("map:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}:place:[1-9][0-9]{0,31}")) throw new IllegalArgumentException("Invalid map digest input");
        return mapSaveHashedProof(owner,resultId,sha256(proof.getBytes(StandardCharsets.UTF_8)));
    }
    public static byte[] mapSaveHashedProof(UUID owner,String resultId,byte[] proofDigest) {
        if(owner==null||resultId==null||!resultId.matches("map:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}:place:[1-9][0-9]{0,31}")||proofDigest==null||proofDigest.length!=32) throw new IllegalArgumentException("Invalid map authority");
        return sha256(SavedPlaceVisitDigests.framedBytes(List.of("pinpop.saved-place-map-save.v1",owner.toString(),resultId,HexFormat.of().formatHex(proofDigest))));
    }
    public static byte[] locationVisit(UUID owner,UUID card,BigDecimal latitude,BigDecimal longitude,BigDecimal accuracy,String capturedAt) {
        Objects.requireNonNull(owner); Objects.requireNonNull(card);
        if (latitude==null || longitude==null || accuracy==null || latitude.abs().compareTo(BigDecimal.valueOf(90))>0
            || longitude.abs().compareTo(BigDecimal.valueOf(180))>0 || accuracy.signum()<0 || !Double.isFinite(accuracy.doubleValue())
            || capturedAt==null || !capturedAt.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}[.][0-9]{3}Z")) throw new IllegalArgumentException("Invalid visit digest input");
        var canonical = new DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.parse(capturedAt));
        if (!capturedAt.equals(canonical)) throw new IllegalArgumentException("Noncanonical visit sample instant");
        return sha256(SavedPlaceVisitDigests.framedBytes(List.of("pinpop.saved-place-visit.location.v1",owner.toString(),card.toString(),"LOCATION",
            plain(latitude),plain(longitude),plain(accuracy),capturedAt)));
    }
    private static String plain(BigDecimal value) {
        if (value.signum() == 0) return "0";
        if (value.precision() > MAX_PLAIN_DECIMAL_CHARS) throw new IllegalArgumentException("Visit decimal exceeds request bound");
        var normalized = value.stripTrailingZeros();
        long scale = normalized.scale();
        long precision = normalized.precision();
        // A short exponent must not expand past the bounded request when framing the digest.
        long length = scale <= 0 ? precision - scale : Math.max(precision, scale) + (scale >= precision ? 2 : 1);
        if (normalized.signum() < 0) length++;
        if (length > MAX_PLAIN_DECIMAL_CHARS) throw new IllegalArgumentException("Visit decimal exceeds request bound");
        return normalized.toPlainString();
    }
    private static byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable",impossible); }
    }
}
