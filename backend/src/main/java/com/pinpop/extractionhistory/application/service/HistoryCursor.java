package com.pinpop.extractionhistory.application.service;

import com.pinpop.extractionhistory.application.port.in.ReadExtractionHistory;
import com.pinpop.extractionhistory.application.port.in.ReadExtractionHistory.Invalid;
import com.pinpop.extractionhistory.application.port.in.ReadExtractionHistory.Lane;
import com.pinpop.extractionjob.application.port.in.ExtractionHistoryCursorSigner;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

public final class HistoryCursor {
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final ExtractionHistoryCursorSigner signer;

    public HistoryCursor(ExtractionHistoryCursorSigner signer) {
        this.signer = signer;
    }

    public record Scope(UUID owner, UUID epoch, Lane lane, UUID source, boolean includeTikTok) { }

    public record Position(Instant time, UUID id) { }

    public String issue(Scope scope, Position after) {
        String keyId = signer.activeKeyId();
        String payload = ENCODER.encodeToString((after.time() + "|" + after.id()).getBytes(StandardCharsets.US_ASCII));
        return keyId + "." + payload + "." + ENCODER.encodeToString(signer.sign(keyId, binding(scope, payload)));
    }

    public Position verify(Scope scope, String value) {
        if (!ReadExtractionHistory.hasCursorSyntax(value)) throw new Invalid();
        String[] parts = value.split("\\.");
        try {
            byte[] signature = Base64.getUrlDecoder().decode(parts[2]);
            if (!ENCODER.encodeToString(signature).equals(parts[2])
                    || !signer.matches(parts[0], binding(scope, parts[1]), signature)) {
                throw new Invalid();
            }
            byte[] decoded = Base64.getUrlDecoder().decode(parts[1]);
            if (!ENCODER.encodeToString(decoded).equals(parts[1])) throw new Invalid();
            String payload = new String(decoded, StandardCharsets.US_ASCII);
            int separator = payload.indexOf('|');
            if (separator < 1) throw new Invalid();
            Instant time = Instant.parse(payload.substring(0, separator));
            UUID id = UUID.fromString(payload.substring(separator + 1));
            if (!payload.equals(time + "|" + id)) throw new Invalid();
            return new Position(time, id);
        } catch (IllegalArgumentException | java.time.DateTimeException failure) {
            throw new Invalid();
        }
    }

    private static String binding(Scope scope, String payload) {
        return String.join("|", scope.owner().toString(), scope.epoch().toString(),
                scope.lane().name(), scope.source() == null ? "-" : scope.source().toString(),
                Boolean.toString(scope.includeTikTok()), payload);
    }
}
