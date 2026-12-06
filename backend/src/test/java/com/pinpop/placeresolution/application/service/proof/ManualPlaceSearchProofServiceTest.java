package com.pinpop.placeresolution.application.service.proof;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase.Candidate;
import com.pinpop.placeresolution.application.port.in.PlaceSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofCommand;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;

class ManualPlaceSearchProofServiceTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000210");
    private static final UUID SEARCH = UUID.fromString("00000000-0000-4000-8000-000000000211");
    private static final String URL = "https://www.instagram.com/p/Db8DtBRvgnl/";
    private static final long NOW = 1_700_000_000;
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC);
    private static PlaceSaveProofKeyring keys() {
        return PlaceSaveProofKeyring.parse("test=" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(new byte[32]), "test");
    }
    private static Candidate candidate(String name) {
        return new Candidate("ms:" + SEARCH + ":kakao:123", "KAKAO", "123", name,
                null, null, null, null, "대구 중구 동성로12길 82", null,
                new BigDecimal("128.596"), new BigDecimal("35.875"),
                "https://place.map.kakao.com/123", 1, "NOT_CONSTRAINED");
    }
    private static ManualPlaceSearchProofService searches() {
        return new ManualPlaceSearchProofService(keys(), CLOCK, new SecureRandom());
    }
    @Test void searchProofBindsOwnerSourceAllCandidatesAndExpiryWithDistinctAad() throws Exception {
        var service = searches();
        var issued = service.issue(OWNER, URL, SEARCH, NOW, List.of(candidate("언덕집")));
        assertThat(issued.expiresAt()).isEqualTo(NOW + 300);
        assertThat(service.verify(issued.token(), OWNER, URL).candidates()).containsExactly(candidate("언덕집"));
        assertThatThrownBy(() -> service.verify(issued.token(), UUID.randomUUID(), URL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.verify(issued.token(), OWNER, URL + "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlaceSaveProofWireCodec.decrypt(PlaceSaveProofWireCodec.parse(issued.token()), keys().activeKey()))
                .isInstanceOf(java.security.GeneralSecurityException.class);
        var expired = new ManualPlaceSearchProofService(keys(), Clock.offset(CLOCK, java.time.Duration.ofSeconds(300)), new SecureRandom());
        assertThatThrownBy(() -> expired.verify(issued.token(), OWNER, URL)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void boundsCountCryptoOverheadAndRejectEntireProviderObservationWithoutTruncating() {
        var service = searches();
        assertThat(service.issue(OWNER, URL, SEARCH, NOW, List.of(candidate("가".repeat(5000)))).token()).hasSizeLessThanOrEqualTo(32768);
        assertThatThrownBy(() -> service.issue(OWNER, URL, SEARCH, NOW, List.of(candidate("가".repeat(10000)))))
                .isInstanceOf(RecoveryJson.TooLarge.class);
    }
    @Test void compositionPreservesManualAbsenceAndExactOrderWithoutExtendingSearchExpiry() {
        var search = searches();
        var issued = search.issue(OWNER, URL, SEARCH, NOW, List.of(candidate("언덕집")));
        var service = new PlaceSaveProofV4Service(keys(), CLOCK, new SecureRandom(),
                command -> { throw new AssertionError("legacy verifier not required"); }, search,
                (query, budget) -> { throw new AssertionError("manual must not inherit source context"); },
                (owner, job, revision, digest, expires, budget) -> { throw new AssertionError("manual has no job"); });
        var selected = List.of(new PlaceSelectionProofUseCase.Selection("MANUAL", candidate("언덕집").candidateId()));
        var result = service.compose(new PlaceSelectionProofUseCase.Command(OWNER, URL, null,
                List.of(issued.token()), selected, System.nanoTime() + 3_000_000_000L));
        assertThat(result).isInstanceOf(PlaceSelectionProofUseCase.Response.class);
        var response = (PlaceSelectionProofUseCase.Response) result;
        assertThat(response.expiresAt()).isEqualTo(Instant.ofEpochSecond(NOW + 300));
        var verified = service.verify(new VerifyPlaceSaveProofCommand(response.saveProof(), response.selectedCandidateIds(), OWNER));
        assertThat(verified).isInstanceOf(VerifiedPlaceSaveHandoff.class);
        var handoff = (VerifiedPlaceSaveHandoff) verified;
        assertThat(handoff.proofVersion()).isEqualTo(4);
        assertThat(handoff.source().resolvedContentType()).isEqualTo("UNKNOWN");
        assertThat(handoff.source().previewObservation()).isNull();
        assertThat(handoff.selectedCandidates().getFirst().captionPlaceName()).isNull();
        assertThat(handoff.selectedCandidates().getFirst().sourceContextReference()).isNull();
        assertThat(handoff.selectedCandidates().getFirst().sourceOrigin()).isEqualTo("MANUAL_USER_SELECTED");
        assertThat(service.verify(new VerifyPlaceSaveProofCommand(response.saveProof(), List.of("other"), OWNER)))
                .isInstanceOf(VerifyPlaceSaveProofResult.Rejected.class);
        assertThat(service.compose(new PlaceSelectionProofUseCase.Command(OWNER, URL, response.saveProof(),
                List.of(issued.token()), selected, System.nanoTime() + 3_000_000_000L)))
                .isEqualTo(new PlaceSelectionProofUseCase.Rejected(PlaceSelectionProofUseCase.Code.PROOF_INVALID));
    }
    @Test void expiredAuthenticatedSearchMapsToExpiredInsteadOfInvalid() {
        var issued=searches().issue(OWNER,URL,SEARCH,NOW,List.of(candidate("언덕집")));
        Clock expiredClock=Clock.offset(CLOCK,java.time.Duration.ofSeconds(300));
        var search=new ManualPlaceSearchProofService(keys(),expiredClock,new SecureRandom());
        var service=new PlaceSaveProofV4Service(keys(),expiredClock,new SecureRandom(),c->{throw new AssertionError();},search,
            (q,b)->{throw new AssertionError();},(o,j,r,d,e,b)->{throw new AssertionError();});
        assertThat(service.compose(new PlaceSelectionProofUseCase.Command(OWNER,URL,null,List.of(issued.token()),
            List.of(new PlaceSelectionProofUseCase.Selection("MANUAL",candidate("언덕집").candidateId())),System.nanoTime()+3_000_000_000L)))
            .isEqualTo(new PlaceSelectionProofUseCase.Rejected(PlaceSelectionProofUseCase.Code.PROOF_EXPIRED));
    }
    @Test void actualEncryptedProofBoundaryIncludesBase64AndEscapedUtf8Overhead() {
        var service=searches();
        int low=0,high=40000;
        while(low+1<high){int mid=(low+high)/2;
            try{service.issue(OWNER,URL,SEARCH,NOW,List.of(candidate("가\"\\".repeat(mid))));low=mid;}
            catch(RecoveryJson.TooLarge overflow){high=mid;}
        }
        var accepted=service.issue(OWNER,URL,SEARCH,NOW,List.of(candidate("가\"\\".repeat(low))));
        assertThat(accepted.token().getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(32768);
        assertThat(service.verify(accepted.token(),OWNER,URL).candidates().getFirst().placeName()).isEqualTo("가\"\\".repeat(low));
        final int rejected=high;
        assertThatThrownBy(()->service.issue(OWNER,URL,SEARCH,NOW,List.of(candidate("가\"\\".repeat(rejected)))))
            .isInstanceOf(RecoveryJson.TooLarge.class);
    }
    @Test void canonicalCodecRejectsDuplicateFieldsMalformedUtf8AndEscapedSurrogates() {
        for(byte[] value:List.of("{\"v\":4,\"v\":4}".getBytes(),new byte[]{(byte)0xc0,(byte)0xaf},"{\"value\":\"\\uD800\"}".getBytes(),"{}{}".getBytes()))
            assertThatThrownBy(()->RecoveryJson.parse(value)).isInstanceOf(IllegalArgumentException.class);
        record Sample(String value) { }
        assertThat(RecoveryJson.encode(new Sample("가"),15)).hasSize(15);
        assertThatThrownBy(()->RecoveryJson.encode(new Sample("가"),14)).isInstanceOf(RecoveryJson.TooLarge.class);
    }

}
