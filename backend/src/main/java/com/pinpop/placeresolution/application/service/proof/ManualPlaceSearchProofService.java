package com.pinpop.placeresolution.application.service.proof;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase.Candidate;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupContract;

/** Search proofs cannot authenticate as a save proof, even under the same keyring. */
public final class ManualPlaceSearchProofService {
    public static final class Expired extends IllegalArgumentException { public Expired() { super("search proof expired"); } }
    public static final String PURPOSE = "MANUAL_PLACE_SEARCH_V1";
    public static final int MAX_TOKEN_BYTES = 32768;
    private final PlaceSaveProofKeyring keys;
    private final PlaceSaveProofWireCodec wire;
    private final Clock clock;
    public ManualPlaceSearchProofService(PlaceSaveProofKeyring keys, Clock clock, SecureRandom random) {
        this.keys = keys; this.clock = clock; this.wire = new PlaceSaveProofWireCodec(random);
    }
    public boolean available() { return keys.enabled(); }
    public Issued issue(UUID ownerId, String normalizedUrl, UUID searchId,
            long observedAt, List<Candidate> candidates) {
        if (!available()) throw new IllegalStateException("search proof unavailable");
        long now = clock.instant().getEpochSecond();
        Claims claims = new Claims(1, PURPOSE, ownerId, normalizedUrl, searchId,
                now, now + 300, observedAt, candidates);
        validate(claims);
        // Four wire segments and unpadded Base64 expansion are included, before allocation.
        int header = "ppsp1".length() + keys.activeKid().length() + 16 + 3;
        int plaintextCap = ((MAX_TOKEN_BYTES - header) * 3 / 4) - 16;
        byte[] bytes = RecoveryJson.encode(claims, plaintextCap);
        try {
            String token = wire.encryptForPurpose(keys.activeKid(), keys.activeKey(), bytes, PURPOSE);
            if (token.length() > MAX_TOKEN_BYTES) throw new RecoveryJson.TooLarge();
            return new Issued(token, claims.expiresAt());
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("search proof unavailable");
        } finally { Arrays.fill(bytes, (byte) 0); }
    }
    public Claims verify(String token, UUID ownerId, String url) {
        if (token == null || token.length() > MAX_TOKEN_BYTES) throw invalid();
        byte[] bytes = null;
        try {
            var parsed = PlaceSaveProofWireCodec.parse(token);
            var key = keys.key(parsed.kid());
            if (key == null) throw invalid();
            bytes = PlaceSaveProofWireCodec.decryptForPurpose(parsed, key, PURPOSE);
            var node = RecoveryJson.parse(bytes);
            if (!node.isObject() || node.size() != 9) throw invalid();
            Claims claims = RecoveryJson.convert(node, Claims.class);
            validate(claims);
            long now = clock.instant().getEpochSecond();
            if (!claims.ownerId().equals(ownerId) || !claims.normalizedUrl().equals(url)
                    || claims.issuedAt() > now + 30) throw invalid();
            if (now >= claims.expiresAt()) throw new Expired();
            return claims;
        } catch (GeneralSecurityException | PlaceSaveProofWireCodec.InvalidWireException failure) {
            throw invalid();
        } finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }
    private static void validate(Claims claims) {
        if (claims.v() != 1 || !PURPOSE.equals(claims.purpose()) || claims.ownerId() == null
                || claims.searchId() == null || claims.normalizedUrl() == null
                || claims.issuedAt() < 0 || claims.expiresAt() - claims.issuedAt() != 300
                || claims.providerObservedAt() > claims.issuedAt() || claims.providerObservedAt() < 0
                || claims.candidates() == null || claims.candidates().isEmpty()
                || claims.candidates().size() > 5) throw invalid();
        var ids = new HashSet<String>();
        for (Candidate c : claims.candidates()) {
            PlaceLookupContract.requireProviderPlaceId(c.providerPlaceId());
            if (!"KAKAO".equals(c.provider()) || !"NOT_CONSTRAINED".equals(c.regionMatch())
                    || !c.candidateId().equals("ms:" + claims.searchId() + ":kakao:" + c.providerPlaceId())
                    || !ids.add(c.providerPlaceId())) throw invalid();
            // Reuse the validated provider observation boundary, including its Unicode and ranges.
            new com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation(
                    c.provider(), c.providerPlaceId(), c.placeName(), c.categoryName(),
                    c.categoryGroupCode(), c.categoryGroupName(), c.phone(), c.addressName(),
                    c.roadAddressName(), c.longitude(), c.latitude(), java.net.URI.create(c.placeUrl()), c.providerRank());
            if (!c.placeUrl().equals("https://place.map.kakao.com/" + c.providerPlaceId())) throw invalid();
        }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid search proof"); }
    public record Issued(String token, long expiresAt) {
        @Override public String toString() { return "IssuedSearchProof[redacted]"; }
    }
    public record Claims(int v, String purpose, UUID ownerId, String normalizedUrl, UUID searchId,
            long issuedAt, long expiresAt, long providerObservedAt, List<Candidate> candidates) {
        public Claims { candidates = List.copyOf(candidates); }
        @Override public String toString() { return "SearchProofClaims[redacted]"; }
    }
}
