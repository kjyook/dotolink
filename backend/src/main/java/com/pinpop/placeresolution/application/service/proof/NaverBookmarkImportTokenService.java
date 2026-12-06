package com.pinpop.placeresolution.application.service.proof;

import com.pinpop.placeresolution.application.port.in.VerifyNaverBookmarkSaveAuthorizationUseCase;
import com.pinpop.placeresolution.application.port.in.VerifyNaverBookmarkDirectSaveUseCase;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkTokens;
import com.pinpop.placeresolution.domain.bookmarkimport.BookmarkText;
import com.pinpop.placeresolution.domain.bookmarkimport.NaverBookmarkPlace;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.AEADBadTagException;
import static com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase.*;

/** Separate AEAD purposes, existing key rotation and strict canonical claims. */
public final class NaverBookmarkImportTokenService
        implements BookmarkTokens, VerifyNaverBookmarkSaveAuthorizationUseCase, VerifyNaverBookmarkDirectSaveUseCase,
                com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase.BookmarkSaveProof {
    private static final String ITEM = "NAVER_BOOKMARK_ITEM_V1", SAVE = "NAVER_BOOKMARK_SAVE_V1";
    private static final String LOCAL_ITEM = "NAVER_BOOKMARK_LOCAL_ITEM_V1", LOCAL_SAVE = "NAVER_BOOKMARK_LOCAL_SAVE_V1";
    private static final String LOCAL_PROOF = "NAVER_BOOKMARK_LOCAL_PROOF_V1";
    private static final String DIRECT_ITEM = "NAVER_BOOKMARK_ITEM_V2";
    private static final String DIRECT_PROOF = "NAVER_BOOKMARK_DIRECT_PROOF_V1";
    private static final String DIRECT_SAVE = "NAVER_BOOKMARK_DIRECT_SAVE_V1";
    public static final String MATCHER = "bookmark-import-match.v1";
    private final PlaceSaveProofKeyring keys;
    private final PlaceSaveProofWireCodec codec;
    private final Clock clock;
    private final String policy;
    private com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkDirectSaveAdmission localRights = (revision, deadline) -> false;
    public NaverBookmarkImportTokenService(PlaceSaveProofKeyring keys, Clock clock, SecureRandom random, String policy) {
        this.keys = keys; this.clock = clock; this.codec = new PlaceSaveProofWireCodec(random); this.policy = policy;
    }
    public NaverBookmarkImportTokenService withLocalRights(
            com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkDirectSaveAdmission rights) {
        this.localRights = java.util.Objects.requireNonNull(rights);
        return this;
    }
    public boolean available() { return keys.enabled() && policy != null && policy.matches("[A-Za-z0-9._-]{1,128}"); }
    public String issue(ItemClaims claims) { validate(claims, claims.owner()); return seal(claims, ITEM); }
    public ItemClaims open(UUID owner, String token, long deadline) {
        ready(deadline);
        var claims = open(token, ITEM, ItemClaims.class);
        validate(claims, owner);
        return claims;
    }
    public record Authorization(ItemClaims item, String candidateId, String proofDigest, Instant expiresAt) {
        @Override public String toString() { return "BookmarkAuthorization[redacted]"; }
    }
    public String authorize(ItemClaims item, String candidateId, String proof, Instant expiresAt) {
        validate(item, item.owner()); BookmarkText.bounded(candidateId, 1024);
        if (!clock.instant().isBefore(expiresAt) || expiresAt.isAfter(item.expiresAt())) throw invalid();
        return seal(new Authorization(item, candidateId, digest(proof), expiresAt), SAVE);
    }
    public void verify(UUID owner, UUID epoch, UUID itemId, String token, String candidateId, String proof, long deadline) {
        ready(deadline);
        var local = tryOpen(token, LOCAL_SAVE, LocalAuthorization.class);
        if (local.isPresent()) {
            var authorized = local.orElseThrow();
            var item = authorized.item();
            if (item == null || item.source() == null || item.approvalId() == null) throw invalid();
            validateDirectItem(item.source(), owner);
            verifyBinding(item.source().snapshot(), epoch, itemId, candidateId, proof,
                    authorized.candidateId(), authorized.proofDigest(), authorized.expiresAt());
            // Receipt replay runs first. A retired approval invalidates this unused authorization token.
            if (!hasLocalApproval(item)) throw invalid();
            return;
        }
        var authorization = open(token, SAVE, Authorization.class);
        validate(authorization.item(), owner);
        verifyBinding(authorization.item(), epoch, itemId, candidateId, proof,
                authorization.candidateId(), authorization.proofDigest(), authorization.expiresAt());
    }

    private void verifyBinding(ItemClaims item, UUID epoch, UUID itemId, String candidateId, String proof,
            String authorizedCandidate, String proofDigest, Instant expiresAt) {
        if (!item.epoch().equals(epoch)) throw new Rejected(Code.EPOCH_CHANGED);
        if (!item.itemId().equals(itemId) || !authorizedCandidate.equals(candidateId)
                || !proofDigest.equals(digest(proof)) || expiresAt.isAfter(item.expiresAt())) throw invalid();
        if (!clock.instant().isBefore(expiresAt)) throw new Rejected(Code.SNAPSHOT_EXPIRED);
    }

    public record LocalProof(String mapProof) {
        @Override public String toString() { return "BookmarkLocalProof[redacted]"; }
    }

    @Override public String wrapLocalProof(String proof) {
        return seal(new LocalProof(proof), LOCAL_PROOF);
    }

    @Override public void lockRevision() { localRights.lockCurrentRevision(); }

    @Override public String unwrapForImport(String proof) {
        return tryOpen(proof, LOCAL_PROOF, LocalProof.class).map(LocalProof::mapProof).orElse(proof);
    }

    public record LocalAuthorization(LocalItemClaims item, String candidateId, String proofDigest, Instant expiresAt) {
        @Override public String toString() { return "BookmarkLocalAuthorization[redacted]"; }
    }

    @Override public String issueLocal(LocalItemClaims item) {
        validateDirectItem(item.source(), item.source().snapshot().owner());
        if (item.approvalId() == null) throw invalid();
        return seal(item, LOCAL_ITEM);
    }

    @Override public Optional<LocalItemClaims> openLocal(UUID owner, String token, long deadline) {
        ready(deadline);
        return tryOpen(token, LOCAL_ITEM, LocalItemClaims.class).map(item -> {
            validateLocal(item, owner);
            return item;
        });
    }

    @Override public String authorizeLocal(LocalItemClaims item, String candidateId, String proof, Instant expiresAt) {
        validateLocal(item, item.source().snapshot().owner());
        BookmarkText.bounded(candidateId, 1024);
        if (!clock.instant().isBefore(expiresAt) || expiresAt.isAfter(item.source().snapshot().expiresAt())) throw invalid();
        return seal(new LocalAuthorization(item, candidateId, digest(proof), expiresAt), LOCAL_SAVE);
    }

    private void validateLocal(LocalItemClaims item, UUID owner) {
        if (item == null || item.source() == null || item.approvalId() == null) throw invalid();
        validateDirectItem(item.source(), owner);
        if (!hasLocalApproval(item)) throw new Rejected(Code.IMPORT_ACCESS_DENIED);
    }

    private boolean hasLocalApproval(LocalItemClaims item) {
        return localRights.localApproval(item.source().snapshot().policyRevision()).filter(item.approvalId()::equals).isPresent();
    }

    @Override public String issueDirect(DirectItemClaims item) {
        validateDirectItem(item, item.snapshot().owner());
        return seal(item, DIRECT_ITEM);
    }

    @Override public Optional<DirectItemClaims> openDirect(UUID owner, String token, long deadline) {
        ready(deadline);
        return tryOpen(token, DIRECT_ITEM, DirectItemClaims.class).map(item -> {
            validateDirectItem(item, owner);
            return item;
        });
    }

    @Override public Resolution prepareDirect(DirectItemClaims item) {
        var snapshot = item.snapshot();
        validateDirectItem(item, snapshot.owner());
        Instant upper = clock.instant().plusSeconds(600);
        Instant expires = snapshot.expiresAt().isBefore(upper) ? snapshot.expiresAt() : upper;
        var place = item.place();
        var tuple = place.identity();
        var claims = new Claims(snapshot.owner(), snapshot.epoch(), snapshot.snapshotId(), snapshot.itemId(),
                snapshot.policyRevision(), place.sid(), new Identity(tuple.title(), tuple.addressKind().name(), tuple.fullAddress()),
                tuple.publicId().value(),
                UUID.randomUUID(), snapshot.issuedAt(), expires);
        String candidate = claims.candidateId().toString();
        String proof = seal(claims, DIRECT_PROOF);
        return new Resolution(ResolutionState.READY, null, new MapSaveRequest(proof, List.of(candidate), List.of()),
                seal(new DirectAuthorization(claims, digest(proof)), DIRECT_SAVE), claims.epoch(), expires);
    }

    public record DirectAuthorization(Claims claims, String proofDigest) {
        @Override public String toString() { return "BookmarkDirectAuthorization[redacted]"; }
    }

    @Override public Optional<Claims> verifyDirect(UUID owner, UUID epoch, UUID itemId, String token,
            String candidateId, String proof, long deadline) {
        if (!available()) return Optional.empty();
        ready(deadline);
        return tryOpen(token, DIRECT_SAVE, DirectAuthorization.class).map(authorization -> {
            var claims = authorization.claims();
            if (claims == null || owner == null || !owner.equals(claims.owner()) || itemId == null
                    || !itemId.equals(claims.itemId()) || claims.candidateId() == null
                    || !claims.candidateId().toString().equals(candidateId)
                    || proof == null || proof.length() > 32768 || !digest(proof).equals(authorization.proofDigest())
                    || !claims.equals(open(proof, DIRECT_PROOF, Claims.class))) throw invalid();
            NaverPublicPlaceIdentity.Tuple tuple;
            try {
                var identity = claims.identity();
                tuple = new NaverPublicPlaceIdentity.Tuple(identity.title(),
                        NaverPublicPlaceIdentity.AddressKind.valueOf(identity.addressKind()), identity.fullAddress());
                new NaverBookmarkPlace(claims.sid(), tuple);
                if (!tuple.title().equals(identity.title()) || !tuple.fullAddress().equals(identity.fullAddress())) throw invalid();
            } catch (IllegalArgumentException | NullPointerException malformed) { throw invalid(); }
            if (claims.epoch() == null || claims.snapshotId() == null || claims.observedAt() == null || claims.expiresAt() == null
                    || !claims.expiresAt().isAfter(claims.observedAt())
                    || claims.expiresAt().isAfter(claims.observedAt().plusSeconds(1800))
                    || !tuple.publicId().value().equals(claims.publicPlaceId())) throw invalid();
            if (!claims.epoch().equals(epoch)) throw new Rejected(Code.EPOCH_CHANGED);
            if (!policy.equals(claims.policyRevision())) throw new Rejected(Code.IMPORT_ACCESS_DENIED);
            if (!clock.instant().isBefore(claims.expiresAt())) throw new Rejected(Code.SNAPSHOT_EXPIRED);
            return claims;
        });
    }

    private void validateDirectItem(DirectItemClaims item, UUID owner) {
        validate(item.snapshot(), owner, 2, DirectItemClaims.MATCHER);
        try {
            var tuple = item.place().identity();
            if (!tuple.title().equals(NaverPublicPlaceIdentity.normalize(item.snapshot().name()))
                    || !tuple.fullAddress().equals(NaverPublicPlaceIdentity.normalize(item.snapshot().address()))) throw invalid();
        } catch (IllegalArgumentException | NullPointerException malformed) {
            throw invalid();
        }
    }

    private void validate(ItemClaims c, UUID owner) {
        validate(c, owner, 1, MATCHER);
    }

    private void validate(ItemClaims c, UUID owner, int version, String matcher) {
        if (!available()) throw new Rejected(Code.IMPORT_DISABLED);
        if (c == null || owner == null || c.version() != version || !owner.equals(c.owner()) || c.epoch() == null
                || c.snapshotId() == null || c.itemId() == null || !policy.equals(c.policyRevision())
                || !matcher.equals(c.matcherRevision()) || c.issuedAt() == null || c.expiresAt() == null
                || c.issuedAt().isAfter(clock.instant().plusSeconds(30)) || !c.expiresAt().isAfter(c.issuedAt())
                || c.expiresAt().isAfter(c.issuedAt().plusSeconds(1800)) || c.collectedCount() < 1 || c.collectedCount() > 1000
                || c.reportedCount() != null && (c.reportedCount() < c.collectedCount() || c.reportedCount() > 1000)) throw invalid();
        if (c.selectionScope() == SelectionScope.COMPLETE_LIST) {
            if (c.completeness() != Completeness.COMPLETE || c.reason() != null || c.reportedCount() == null
                    || c.reportedCount() != c.collectedCount()) throw invalid();
        } else if (c.selectionScope() != SelectionScope.OBSERVED_ROWS || c.completeness() != Completeness.PARTIAL
                || c.reason() == null || c.reason() == CoverageReason.SOURCE_CHANGED) throw invalid();
        BookmarkText.bounded(c.name(), 1024); BookmarkText.bounded(c.address(), 2048);
        if (!clock.instant().isBefore(c.expiresAt())) throw new Rejected(Code.SNAPSHOT_EXPIRED);
    }
    private String seal(Object claims, String purpose) {
        if (!available()) throw new Rejected(Code.IMPORT_DISABLED);
        byte[] plaintext = RecoveryJson.encode(claims, LOCAL_PROOF.equals(purpose) ? 65_536 : 20_000);
        try { return codec.encryptForPurpose(keys.activeKid(), keys.activeKey(), plaintext, purpose); }
        catch (java.security.GeneralSecurityException failure) { throw new Rejected(Code.IMPORT_DISABLED); }
        finally { Arrays.fill(plaintext, (byte) 0); }
    }
    private <T> T open(String token, String purpose, Class<T> type) {
        return tryOpen(token, purpose, type).orElseThrow(NaverBookmarkImportTokenService::invalid);
    }

    private <T> Optional<T> tryOpen(String token, String purpose, Class<T> type) {
        if (token == null || token.length() > (LOCAL_PROOF.equals(purpose) ? 135168 : 32768)) throw invalid();
        byte[] plaintext = null;
        try {
            var wire = PlaceSaveProofWireCodec.parse(token);
            var key = keys.key(wire.kid()); if (key == null) return Optional.empty();
            plaintext = PlaceSaveProofWireCodec.decryptForPurpose(wire, key, purpose);
            int limit = LOCAL_PROOF.equals(purpose) ? 65_536 : 20_000;
            var value = RecoveryJson.convert(LOCAL_PROOF.equals(purpose) ? RecoveryJson.parse(plaintext, limit) : RecoveryJson.parse(plaintext), type);
            if (value == null || !MessageDigest.isEqual(plaintext, RecoveryJson.encode(value, limit))) throw invalid();
            return Optional.of(value);
        } catch (AEADBadTagException otherPurpose) { return Optional.empty(); }
        catch (Rejected failure) { throw failure; }
        catch (Exception failure) { throw invalid(); }
        finally { if (plaintext != null) Arrays.fill(plaintext, (byte) 0); }
    }
    private void ready(long deadline) {
        if (!available()) throw new Rejected(Code.IMPORT_DISABLED);
        if (deadline - System.nanoTime() <= 0) throw new Rejected(Code.PROVIDER_UNAVAILABLE);
    }
    private static String digest(String proof) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(proof.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static Rejected invalid() { return new Rejected(Code.TOKEN_INVALID); }
}
