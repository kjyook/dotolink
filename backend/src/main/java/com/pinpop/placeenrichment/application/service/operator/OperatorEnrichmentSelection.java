package com.pinpop.placeenrichment.application.service.operator;

import static com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** Closed input normalization, version keys, and pagination binding. */
final class OperatorEnrichmentSelection {
    private static final String UUID_V5 = "[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final String UUID_V4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final String HEX = "[0-9a-f]{64}";
    private static final Duration RANGE = Duration.ofDays(90);
    private static final String KEY = "ops-enrich-v1.";
    private OperatorEnrichmentSelection() {}

    record Key(UUID id, Instant issuedAt, Instant expiresAt, byte[] digest) {}

    static Key key(String value, Instant now) {
        if (value == null || !value.matches("ops-enrich-v1\\.[0-9]{13}\\." + UUID_V4)) {
            throw new Rejected(Failure.INVALID_KEY);
        }
        Instant issued = Instant.ofEpochMilli(Long.parseLong(value.substring(KEY.length(), KEY.length() + 13)));
        if (!issued.isBefore(now.plusSeconds(120))) throw new Rejected(Failure.INVALID_KEY);
        Instant expires = issued.plus(Duration.ofHours(24));
        if (!expires.isAfter(now)) throw new Rejected(Failure.KEY_EXPIRED);
        return new Key(UUID.fromString(value.substring(KEY.length() + 14)), issued, expires, digest(value));
    }

    static byte[] bodyDigest(List<Selection> items) {
        if (items == null || items.isEmpty() || items.size() > BATCH_LIMIT) throw invalid();
        var unique = new HashSet<UUID>();
        var fields = new java.util.ArrayList<String>(items.size() * 2 + 1);
        fields.add("operator-enrichment-retry.v1");
        for (var item : items) {
            if (item == null || item.publicPlaceId() == null || !item.publicPlaceId().toString().matches(UUID_V5)
                    || item.selectionVersion() == null || !item.selectionVersion().matches(HEX)
                    || !unique.add(item.publicPlaceId())) throw invalid();
            fields.add(item.publicPlaceId().toString());
            fields.add(item.selectionVersion());
        }
        return digest(fields.toArray(String[]::new));
    }

    static Filters normalize(Filters value) {
        Objects.requireNonNull(value);
        if (value.limit() < 1 || value.limit() > PAGE_LIMIT || value.status() == null) throw invalid();
        String query = value.query() == null ? "" : value.query();
        if (query.codePointCount(0, query.length()) > 100 || query.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        query = label(query);
        Instant from = value.updatedFrom(), to = value.updatedTo();
        try {
            if (from == null && to != null) from = to.minus(RANGE);
            if (to == null && from != null) to = from.plus(RANGE);
            if (from != null && (!from.isBefore(to) || Duration.between(from, to).compareTo(RANGE) > 0)) throw invalid();
        } catch (java.time.DateTimeException | ArithmeticException invalidRange) {
            throw invalid();
        }
        return new Filters(value.status(), query, value.retryableOnly(), from, to, value.limit(), value.cursor());
    }

    static String label(String value) {
        return value == null ? "" : Normalizer.normalize(value.strip(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    static UUID after(UUID epoch, Filters filters) {
        String cursor = filters.cursor();
        if (cursor == null) return null;
        try {
            if (!cursor.matches("[A-Za-z0-9_-]{135}")) throw new IllegalArgumentException();
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
            if (!decoded.matches(UUID_V5 + "\\." + HEX) || !decoded.substring(37).equals(binding(epoch, filters))) {
                throw new IllegalArgumentException();
            }
            var id = UUID.fromString(decoded.substring(0, 36));
            if (!cursor.equals(cursor(epoch, filters, id))) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException malformed) {
            throw new Rejected(Failure.INVALID_CURSOR);
        }
    }

    static String cursor(UUID epoch, Filters filters, UUID after) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((after + "." + binding(epoch, filters)).getBytes(StandardCharsets.US_ASCII));
    }

    private static String binding(UUID epoch, Filters filter) {
        return hex("operator-place-keyset.v2", epoch.toString(), "publicPlaceId:asc",
                filter.status().name(), filter.query(), Boolean.toString(filter.retryableOnly()),
                Objects.toString(filter.updatedFrom(), ""), Objects.toString(filter.updatedTo(), ""), Integer.toString(filter.limit()));
    }

    static String hex(String... fields) { return HexFormat.of().formatHex(digest(fields)); }
    private static byte[] digest(String... fields) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                var data = field.getBytes(StandardCharsets.UTF_8);
                hash.update(ByteBuffer.allocate(4).putInt(data.length).array());
                hash.update(data);
            }
            return hash.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Rejected invalid() { return new Rejected(Failure.INVALID_REQUEST); }
}
