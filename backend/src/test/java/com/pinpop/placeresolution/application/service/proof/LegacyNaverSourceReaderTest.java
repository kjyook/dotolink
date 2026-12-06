package com.pinpop.placeresolution.application.service.proof;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class LegacyNaverSourceReaderTest {
    final UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID(),job=UUID.randomUUID();
    final Clock clock=Clock.fixed(Instant.parse("2026-10-17T00:00:00Z"),ZoneOffset.UTC);
    final PlaceSaveProofKeyring keys=PlaceSaveProofKeyring.parse("legacy="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"legacy");
    final NeutralPlaceAccessUseCase access=mock(NeutralPlaceAccessUseCase.class);
    final NaverSelectionProofUseCase current=mock(NaverSelectionProofUseCase.class);
    final NaverDurableSourceService reader=new NaverDurableSourceService(access,()->current,clock,()->keys,new java.security.SecureRandom());
    @Test void predecessorProjectionAndPurposeRemainExactAndCannotAuthorizeSuccessorWrites()throws Exception {
        byte[] old=LegacyNaverResultTestFixture.payload(epoch);
        assertThat(reader.supportsCurrent(old)).isFalse();
        var projected=reader.projectLegacy(owner,job,1,"c".repeat(64),clock.instant().plusSeconds(600),epoch,old,Long.MAX_VALUE);
        assertThat(projected.selection().keySet()).containsExactlyInAnyOrder("source","places","recovery","lookupDiagnostic");
        assertThat(projected.saveProof()).isNotNull();assertThat(projected.saveProofExpiresAt()).isEqualTo(clock.instant().plusSeconds(600));
        var wire=PlaceSaveProofWireCodec.parse(projected.saveProof());
        byte[] plaintext=PlaceSaveProofWireCodec.decryptForPurpose(wire,keys.activeKey(),"PLACE_SAVE_SELECTION_V5");
        try {
            var claims=RecoveryJson.parse(plaintext).object();
            assertThat(claims).containsEntry("version",new java.math.BigDecimal(5)).containsEntry("purpose","PLACE_SAVE_SELECTION_V5").containsEntry("mode","AUTO_INVENTORY").containsEntry("selectionDigest",null);
            String text=new String(plaintext,java.nio.charset.StandardCharsets.UTF_8);
            assertThat(text).doesNotContain("publicPlaceId","identityScheme","tupleDigest","mapActionEvidenceKind","PLACE_SAVE_SELECTION_V6");
            assertThatThrownBy(()->PlaceSaveProofWireCodec.decryptForPurpose(wire,keys.activeKey(),"PLACE_SAVE_SELECTION_V6")).isInstanceOf(java.security.GeneralSecurityException.class);
        }finally{Arrays.fill(plaintext,(byte)0);}
        var authority=mock(NeutralProofAuthority.class);var identities=mock(NaverCandidateAuthorityUseCase.class);
        var successor=new NaverSelectionProofService(keys,clock,new java.security.SecureRandom(),access,identities,authority);
        assertThatThrownBy(()->successor.verify(owner,projected.saveProof(),List.of(LegacyNaverResultTestFixture.CANDIDATE_ID),Long.MAX_VALUE)).isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
        assertThatThrownBy(()->successor.compose(new NaverSelectionProofUseCase.Command(owner,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,1),LegacyNaverResultTestFixture.URL,null,projected.saveProof(),List.of(),List.of(new NaverSelectionProofUseCase.Input(LegacyNaverResultTestFixture.CANDIDATE_ID,"pc-1","AUTO",null,null)),Long.MAX_VALUE))).isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
        verifyNoInteractions(current,authority,identities);
    }
    @Test void highResolutionClockStillReturnsCanonicalMicrosecondWireExpiry() {
        var precise=Clock.fixed(clock.instant().plusNanos(123456789),ZoneOffset.UTC);
        var reader=new NaverDurableSourceService(access,()->current,precise,()->keys,new java.security.SecureRandom());
        var result=reader.projectLegacy(owner,job,1,"c".repeat(64),precise.instant().plusSeconds(3600),epoch,LegacyNaverResultTestFixture.payload(epoch),Long.MAX_VALUE);
        assertThat(result.saveProofExpiresAt().getNano()%1000).isZero();
        assertThat(result.saveProofExpiresAt()).isBeforeOrEqualTo(precise.instant().plusSeconds(900));
    }
    @Test void candidateFreeLegacyReadDoesNotLoadKeysOrInvokeAnyIssuer() {
        var data=LegacyNaverSourceReader.open(access,owner,epoch,LegacyNaverResultTestFixture.payload(epoch),Long.MAX_VALUE);
        var empty=new LegacyNaverSourceReader.LegacyDurable(epoch,new LegacyNaverSourceReader.LegacySelection(data.selection().source(),List.of(),new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND","SEARCH"),null),data.source(),List.of(),data.rightsBindings(),null);
        var noIssuer=new NaverDurableSourceService(access,()->{throw new AssertionError("current issuer accessed");},clock,()->{throw new AssertionError("legacy keys accessed");},new java.security.SecureRandom());
        var projected=noIssuer.projectLegacy(owner,job,1,"c".repeat(64),clock.instant().plusSeconds(600),epoch,RecoveryJson.encode(empty,262144),Long.MAX_VALUE);
        assertThat(projected.saveProof()).isNull();assertThat(projected.saveProofExpiresAt()).isNull();verifyNoInteractions(current);
    }
    @Test void currentPayloadUnknownFieldsAndChangedLegacyContentCannotBeRelabeled() {
        var old=new String(LegacyNaverResultTestFixture.payload(epoch),java.nio.charset.StandardCharsets.UTF_8);
        for(String bytes:List.of(old.replaceFirst("\\{","{\"schemaVersion\":\"naver-source-durable.v2\","),old.replace("이전 카페","변경 카페"),old.replace("\"regionMismatch\":0","\"regionMismatch\":1")))
            assertThatThrownBy(()->reader.projectLegacy(owner,job,1,"c".repeat(64),clock.instant().plusSeconds(600),epoch,bytes.getBytes(java.nio.charset.StandardCharsets.UTF_8),Long.MAX_VALUE)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(current);
    }
    @Test void legacySearchPathPreservesLiteralPlusAndStrictUtf8InsteadOfFormDecoding() {
        String name="카페+하나",address="서울 중구 1";
        String encoded=java.net.URLEncoder.encode(name+" "+address,java.nio.charset.StandardCharsets.UTF_8).replace("+","%20");
        for(String path:List.of(encoded,encoded.replace("%2B","+")))assertThat(legacySearch(name,address,path).name()).isEqualTo(name);
        for(String path:List.of(encoded.replace("%2B","%20"),encoded.replace("%2B","%252B"),encoded+"%",encoded.replace("%2B","%GG")))
            assertThatThrownBy(()->legacySearch(name,address,path)).isInstanceOf(IllegalArgumentException.class);
        String replacementName="카페\uFFFD";
        String replacement=java.net.URLEncoder.encode(replacementName+" "+address,java.nio.charset.StandardCharsets.UTF_8).replace("+","%20");
        assertThatThrownBy(()->legacySearch(replacementName,address,replacement.replace("%EF%BF%BD","%E3"))).isInstanceOf(IllegalArgumentException.class);
    }
    private LegacyNaverSourceReader.LegacyCandidate legacySearch(String name,String address,String path) {
        return new LegacyNaverSourceReader.LegacyCandidate("pc-1:naver:legacy-1","pc-1",name,null,
                NaverPlaceCandidate.LibraryCategory.CAFE,NaverPlaceCandidate.CATEGORY_POLICY_VERSION,address,null,
                NaverPlaceCandidate.Match.NOT_CONSTRAINED,new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED),
                null,null,null,null,null,NaverPlaceCandidate.IdentitySelection.NEW,List.of(),
                new NaverPlaceCandidate.MapAction("NAVER",NaverPlaceCandidate.MapActionMode.SEARCH,"https://map.naver.com/p/search/"+path,NaverPlaceCandidate.MapActionProvenance.NAME_ADDRESS),
                NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,"a".repeat(64),"offline-rights",epoch);
    }
    @Test void epochDeadlineAndCurrentRightsStillFenceLegacyReading() {
        byte[] old=LegacyNaverResultTestFixture.payload(epoch);
        assertThatThrownBy(()->reader.projectLegacy(owner,job,1,"c".repeat(64),clock.instant().plusSeconds(600),UUID.randomUUID(),old,Long.MAX_VALUE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->reader.projectLegacy(owner,job,1,"c".repeat(64),clock.instant().plusSeconds(600),epoch,old,0)).isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
        doThrow(new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE)).when(access).require(any(),any(),anyList(),eq(false));
        assertThatThrownBy(()->reader.projectLegacy(owner,job,1,"c".repeat(64),clock.instant().plusSeconds(600),epoch,old,Long.MAX_VALUE)).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
        verifyNoInteractions(current);
    }
}
