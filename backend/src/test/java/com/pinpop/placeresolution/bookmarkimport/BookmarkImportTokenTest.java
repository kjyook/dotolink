package com.pinpop.placeresolution.bookmarkimport;

import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.application.port.in.NaverCandidateAuthorityUseCase;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase.*;
import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkTokens;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.domain.bookmarkimport.NaverBookmarkPlace;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class BookmarkImportTokenTest {
    private final Instant now = Instant.parse("2026-11-09T00:00:00Z");
    private final UUID owner = UUID.randomUUID(), epoch = UUID.randomUUID(), itemId = UUID.randomUUID();
    private final PlaceSaveProofKeyring keys = PlaceSaveProofKeyring.parse("fixture=" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]), "fixture");
    private NaverBookmarkImportTokenService service(Instant time) {
        return new NaverBookmarkImportTokenService(keys, Clock.fixed(time, ZoneOffset.UTC), new SecureRandom(), "fixture.v1");
    }
    private BookmarkTokens.ItemClaims claims() {
        return new BookmarkTokens.ItemClaims(1, owner, epoch, UUID.randomUUID(), itemId, "합성 장소", "서울 합성로 1",
                Completeness.PARTIAL, SelectionScope.OBSERVED_ROWS, CoverageReason.FETCH_INCOMPLETE, 22, 20,
                "fixture.v1", "bookmark-import-match.v1", now, now.plusSeconds(1800));
    }
    @Test void ownerPurposeProofAndRowCannotBeSubstituted() {
        var service = service(now); var claims = claims(); String item = service.issue(claims);
        assertEquals(claims, service.open(owner, item, deadline()));
        assertThrows(Rejected.class, () -> service.open(UUID.randomUUID(), item, deadline()));
        String authorization = service.authorize(claims, "candidate", "opaque-map-proof", now.plusSeconds(600));
        assertDoesNotThrow(() -> service.verify(owner, epoch, itemId, authorization, "candidate", "opaque-map-proof", deadline()));
        assertThrows(Rejected.class, () -> service.open(owner, authorization, deadline()));
        assertThrows(Rejected.class, () -> service.verify(owner, epoch, itemId, item, "candidate", "opaque-map-proof", deadline()));
        assertThrows(Rejected.class, () -> service.verify(owner, epoch, UUID.randomUUID(), authorization, "candidate", "opaque-map-proof", deadline()));
        assertThrows(Rejected.class, () -> service.verify(owner, epoch, itemId, authorization, "candidate", "another-valid-map-proof", deadline()));
        assertEquals(Code.EPOCH_CHANGED, assertThrows(Rejected.class, () -> service.verify(owner, UUID.randomUUID(), itemId, authorization, "candidate", "opaque-map-proof", deadline())).code());
    }
    @Test void expiryAndCoverageCannotBePromoted() {
        String item = service(now).issue(claims());
        assertEquals(Code.SNAPSHOT_EXPIRED, assertThrows(Rejected.class, () -> service(now.plusSeconds(1800)).open(owner, item, deadline())).code());
        var invalid = new BookmarkTokens.ItemClaims(1, owner, epoch, UUID.randomUUID(), itemId, "합성", "합성로 1",
                Completeness.COMPLETE, SelectionScope.COMPLETE_LIST, null, 22, 20, "fixture.v1", "bookmark-import-match.v1", now, now.plusSeconds(1800));
        assertThrows(Rejected.class, () -> service(now).issue(invalid));
        assertThrows(Rejected.class, () -> service(now).authorize(claims(), "candidate", "proof", now.plusSeconds(1801)));
    }

    @Test void directProofBindsSnapshotIdentityOwnerEpochRevisionAndExpiry() {
        var service = service(now);
        var item = directItem();
        String token = service.issueDirect(item);
        assertEquals(item, service.openDirect(owner, token, deadline()).orElseThrow());
        assertTrue(service.openDirect(owner, service.issue(claims()), deadline()).isEmpty());
        assertThrows(Rejected.class, () -> service.open(owner, token, deadline()));
        assertThrows(Rejected.class, () -> service.openDirect(UUID.randomUUID(), token, deadline()));

        var result = service.prepareDirect(item);
        var request = result.saveRequest();
        String candidate = request.selectedCandidateIds().getFirst(), proof = request.saveProof(), auth = result.saveAuthorizationToken();
        var bound = service.verifyDirect(owner, epoch, itemId, auth, candidate, proof, deadline()).orElseThrow();
        assertEquals(item.snapshot().snapshotId(), bound.snapshotId());
        assertEquals(item.place().sid(), bound.sid());
        var identity = item.place().identity();
        assertEquals(identity.title(), bound.identity().title());
        assertEquals(identity.addressKind().name(), bound.identity().addressKind());
        assertEquals(identity.fullAddress(), bound.identity().fullAddress());
        assertEquals(NaverPublicPlaceIdentity.fromProjection(item.snapshot().name(), item.snapshot().address(), null).publicId().value(),
                bound.publicPlaceId());
        assertNotEquals(new NaverPublicPlaceIdentity.Tuple("합성 장소", NaverPublicPlaceIdentity.AddressKind.ROAD,
                "서울 합성로 1").publicId().value(), bound.publicPlaceId());

        assertThrows(Rejected.class, () -> service.verifyDirect(UUID.randomUUID(), epoch, itemId, auth, candidate, proof, deadline()));
        assertThrows(Rejected.class, () -> service.verifyDirect(owner, epoch, UUID.randomUUID(), auth, candidate, proof, deadline()));
        assertThrows(Rejected.class, () -> service.verifyDirect(owner, epoch, itemId, auth, "other-candidate", proof, deadline()));
        assertThrows(Rejected.class, () -> service.verifyDirect(owner, epoch, itemId, auth, candidate, service.prepareDirect(item).saveRequest().saveProof(), deadline()));
        assertEquals(Code.EPOCH_CHANGED, assertThrows(Rejected.class, () ->
                service.verifyDirect(owner, UUID.randomUUID(), itemId, auth, candidate, proof, deadline())).code());
        assertEquals(Code.SNAPSHOT_EXPIRED, assertThrows(Rejected.class, () -> service(result.expiresAt())
                .verifyDirect(owner, epoch, itemId, auth, candidate, proof, deadline())).code());
        var otherRevision = new NaverBookmarkImportTokenService(keys, Clock.fixed(now, ZoneOffset.UTC), new SecureRandom(), "fixture.v2");
        assertEquals(Code.IMPORT_ACCESS_DENIED, assertThrows(Rejected.class, () ->
                otherRevision.verifyDirect(owner, epoch, itemId, auth, candidate, proof, deadline())).code());
    }

    @Test void directAndLegacyProofPurposesCannotBeInterchanged() {
        var service = service(now);
        var ready = service.prepareDirect(directItem());
        String direct = ready.saveRequest().saveProof(), candidate = ready.saveRequest().selectedCandidateIds().getFirst();
        assertTrue(direct.startsWith("ppsp1."));
        assertThrows(Rejected.class, () -> service.verify(owner, epoch, itemId, ready.saveAuthorizationToken(), candidate, direct, deadline()));
        String legacy = service.authorize(claims(), "candidate", "map-proof", now.plusSeconds(60));
        assertTrue(service.verifyDirect(owner, epoch, itemId, legacy, "candidate", "map-proof", deadline()).isEmpty());
        assertDoesNotThrow(() -> service.verify(owner, epoch, itemId, legacy, "candidate", "map-proof", deadline()));
        var regular = new NaverSelectionProofService(keys, Clock.fixed(now, ZoneOffset.UTC), new SecureRandom(),
                mock(NeutralPlaceAccessService.class), mock(NaverCandidateAuthorityUseCase.class), mock(NeutralProofAuthority.class));
        assertEquals(NaverSelectionProofUseCase.Code.PROOF_INVALID, assertThrows(NaverSelectionProofUseCase.Rejected.class,
                () -> regular.verify(owner, direct, List.of(candidate), deadline())).code());
    }

    private BookmarkTokens.DirectItemClaims directItem() {
        String name = "합성 장소", address = "서울 합성로 1 지하1층 201호";
        var snapshot = new BookmarkTokens.ItemClaims(2, owner, epoch, UUID.randomUUID(), itemId, name, address,
                Completeness.PARTIAL, SelectionScope.OBSERVED_ROWS, CoverageReason.FETCH_INCOMPLETE, 22, 20,
                "fixture.v1", BookmarkTokens.DirectItemClaims.MATCHER, now, now.plusSeconds(1800));
        return new BookmarkTokens.DirectItemClaims(snapshot, new NaverBookmarkPlace("901",
                NaverPublicPlaceIdentity.fromProjection(name, address, null)));
    }
    private static long deadline() { return System.nanoTime() + 1_000_000_000L; }
}
