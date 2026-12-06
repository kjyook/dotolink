package com.pinpop.placeresolution.application.service.proof;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.contextcache.*;

class ManualSourceCompositionTest {
    static final UUID OWNER=UUID.randomUUID(), JOB=UUID.randomUUID(), SEARCH=UUID.randomUUID(), SNAPSHOT=UUID.randomUUID();
    static final String URL="https://www.instagram.com/reel/DemoPlace4X/";
    static final long NOW=1700000000;
    static final Clock CLOCK=Clock.fixed(Instant.ofEpochSecond(NOW),ZoneOffset.UTC);
    static final VerifiedPlaceSaveHandoff.Source SOURCE=new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","REEL",null);
    static final VerifiedPlaceSaveHandoff.SourceContextReference REF=new VerifiedPlaceSaveHandoff.SourceContextReference(SNAPSHOT,new byte[32],new byte[32],new byte[32]);
    static final String ID="ms:"+SEARCH+":kakao:123";
    final AtomicBoolean rights=new AtomicBoolean(true),ready=new AtomicBoolean(true);
    final PlaceSaveProofKeyring keys=PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test");
    final ManualPlaceSearchProofService searches=new ManualPlaceSearchProofService(keys,CLOCK,new SecureRandom());
    PlaceSaveProofV4Service service(String name,String address) {
        return new PlaceSaveProofV4Service(keys,CLOCK,new SecureRandom(),c->{throw new AssertionError();},searches,
            (q,b)-> q.placeContextIds().equals(List.of("pc-1")) ? new SourceContextReferenceResolution.Resolved(SNAPSHOT,Map.of("pc-1",name),
                Map.of("pc-1",new SourceContextReferenceResolution.SourceEntry(name,null,address))) : new SourceContextReferenceResolution.Rejected(SourceContextReferenceResolution.Reason.MISMATCH),
            (o,j,r,d,e,b)->rights.get()&&o.equals(OWNER)&&j.equals(JOB)&&r==1)
            .withManualSourceAuthority((o,j,r,b)-> o.equals(OWNER)&&j.equals(JOB)&&r==1&&rights.get() ?
                new ManualSourceAuthority.Resolved(new ManualSourceAuthority.Source(URL,"INSTAGRAM","REEL",null),new ManualSourceAuthority.Reference(SNAPSHOT,new byte[32],new byte[32],new byte[32]),new ManualSourceAuthority.Binding(JOB,1,new byte[32],NOW+120), List.of("pc-1")) :
                new ManualSourceAuthority.Rejected(ManualSourceAuthority.Reason.INVALID),ready::get);
    }
    String search() { return searches.issue(OWNER,URL,SEARCH,NOW-10,List.of(new ManualPlaceSearchUseCase.Candidate(ID,"KAKAO","123","카페무네",null,null,null,null,"서울 용산구 청파동3가 24-50","서울 용산구 청파로45길 3",new BigDecimal("127"),new BigDecimal("37"),"https://place.map.kakao.com/123",1,"NOT_CONSTRAINED"))).token(); }
    PlaceSelectionProofUseCase.Command command(UUID owner,String url,String base,List<PlaceSelectionProofUseCase.Selection> selections) {
        return new PlaceSelectionProofUseCase.Command(owner,url,base,List.of(search()),selections,System.nanoTime()+3_000_000_000L);
    }
    PlaceSelectionProofUseCase.Selection selection(UUID job,long revision,String row) { return new PlaceSelectionProofUseCase.Selection("MANUAL",ID,new PlaceSelectionProofUseCase.SourceContext(job,revision,row)); }
    @Test void emptyAutomaticInventoryMatchesAndCanonicalRoundTripPreservesManualOriginObservedTimeAndMinimumExpiry() {
        var service=service("카페무네","서울 용산구 청파로45길 3 3층");
        var composed=(PlaceSelectionProofUseCase.Response)service.compose(command(OWNER,URL,null,List.of(selection(JOB,1,"pc-1"))));
        assertThat(composed.expiresAt()).isEqualTo(Instant.ofEpochSecond(NOW+120));
        var handoff=(VerifiedPlaceSaveHandoff)service.verify(new VerifyPlaceSaveProofCommand(composed.saveProof(),composed.selectedCandidateIds(),OWNER,true));
        var c=handoff.selectedCandidates().getFirst();
        assertThat(c.captionPlaceName()).isEqualTo("카페무네"); assertThat(c.placeContextId()).isEqualTo("pc-1");
        assertThat(c.sourceOrigin()).isEqualTo("MANUAL_USER_SELECTED"); assertThat(c.providerObservedAt()).isEqualTo(NOW-10);
        assertThat(handoff.asyncBinding().jobId()).isEqualTo(JOB); assertThat(handoff.source()).isEqualTo(SOURCE);
        rights.set(false);assertThat(service.verify(new VerifyPlaceSaveProofCommand(composed.saveProof(),composed.selectedCandidateIds(),OWNER))).isInstanceOf(VerifyPlaceSaveProofResult.Rejected.class);
    }
    @Test void validMismatchKeepsPlaceAndAsyncRightsWithoutSourceTuple() {
        for(var entry:List.of(List.of("다른 카페","서울 용산구 청파로45길 3"),List.of("카페무네","서울 용산구 청파로45길 4"),List.of("카페무네","청파로45길 3"))) {
            var service=service(entry.get(0),entry.get(1));var response=(PlaceSelectionProofUseCase.Response)service.compose(command(OWNER,URL,null,List.of(selection(JOB,1,"pc-1"))));
            var handoff=(VerifiedPlaceSaveHandoff)service.verify(new VerifyPlaceSaveProofCommand(response.saveProof(),response.selectedCandidateIds(),OWNER));
            assertThat(handoff.asyncBinding()).isNotNull(); assertThat(handoff.source()).isEqualTo(SOURCE);
            var c=handoff.selectedCandidates().getFirst();assertThat(c.sourceContextReference()).isNull();assertThat(c.captionPlaceName()).isNull();assertThat(c.placeContextId()).isNull();
        }
    }
    @Test void wrongOwnerUrlRevisionRowJobAndSynchronousBaseAreNotMisclassifiedAsNameMismatch() {
        var s=service("카페무네","서울 용산구 청파로45길 3");
        for(var command:List.of(command(UUID.randomUUID(),URL,null,List.of(selection(JOB,1,"pc-1"))),command(OWNER,URL+"x",null,List.of(selection(JOB,1,"pc-1"))),
            command(OWNER,URL,null,List.of(selection(JOB,2,"pc-1"))),command(OWNER,URL,null,List.of(selection(JOB,1,"pc-2"))),command(OWNER,URL,null,List.of(selection(UUID.randomUUID(),1,"pc-1")))))
            assertThat(s.compose(command)).isEqualTo(new PlaceSelectionProofUseCase.Rejected(PlaceSelectionProofUseCase.Code.PROOF_INVALID));
        ready.set(false);assertThat(s.compose(command(OWNER,URL,null,List.of(selection(JOB,1,"pc-1"))))).isEqualTo(new PlaceSelectionProofUseCase.Rejected(PlaceSelectionProofUseCase.Code.UNAVAILABLE));
    }
    @Test void synchronousOrDifferentAsyncBaseAndMixedJobsCannotBindManualContext() {
        var s=service("카페무네","서울 용산구 청파로45길 3");
        var c=automatic("456");
        var otherBinding=new PlaceSaveProofClaimsV4.AsyncBinding(UUID.randomUUID(),1,new byte[32],NOW+120);
        for(var binding:Arrays.asList(null,otherBinding,new PlaceSaveProofClaimsV4.AsyncBinding(JOB,2,new byte[32],NOW+120),
                new PlaceSaveProofClaimsV4.AsyncBinding(JOB,1,new byte[]{1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0},NOW+120),
                new PlaceSaveProofClaimsV4.AsyncBinding(JOB,1,new byte[32],NOW+119))) {
            String base=s.issueInventory(OWNER,"base",SOURCE,List.of(c),binding);
            assertThat(s.compose(command(OWNER,URL,base,List.of(selection(JOB,1,"pc-1"))))).isEqualTo(new PlaceSelectionProofUseCase.Rejected(PlaceSelectionProofUseCase.Code.PROOF_INVALID));
        }
        assertThat(s.compose(command(OWNER,URL,null,List.of(selection(JOB,1,"pc-1"),selection(UUID.randomUUID(),1,"pc-1")))))
            .isEqualTo(new PlaceSelectionProofUseCase.Rejected(PlaceSelectionProofUseCase.Code.PROOF_INVALID));
    }
    @Test void automaticAndManualSelectionsCannotReuseRowOrProvider() {
        var s=service("카페무네","서울 용산구 청파로45길 3");
        for(String provider:List.of("123","456")) {
            var c=automatic(provider);
            String base=s.issueInventory(OWNER,"base",SOURCE,List.of(c),new PlaceSaveProofClaimsV4.AsyncBinding(JOB,1,new byte[32],NOW+120));
            var actual=s.compose(command(OWNER,URL,base,List.of(new PlaceSelectionProofUseCase.Selection("AUTO",c.candidateId()),selection(JOB,1,"pc-1"))));
            assertThat(actual).isEqualTo(new PlaceSelectionProofUseCase.Rejected(provider.equals("123")
                ? PlaceSelectionProofUseCase.Code.DUPLICATE_PROVIDER_SELECTION : PlaceSelectionProofUseCase.Code.PROOF_INVALID));
        }
    }
    @Test void expiryAndUnavailableAuthorityKeepTypedErrorsAndLegacyManualDoesNotRequireV20() {
        for(var reason:ManualSourceAuthority.Reason.values()) {
            var s=service("카페무네","서울 용산구 청파로45길 3")
                .withManualSourceAuthority((o,j,r,b)->new ManualSourceAuthority.Rejected(reason),()->true);
            assertThat(s.compose(command(OWNER,URL,null,List.of(selection(JOB,1,"pc-1"))))).isEqualTo(new PlaceSelectionProofUseCase.Rejected(switch(reason) {
                case INVALID -> PlaceSelectionProofUseCase.Code.PROOF_INVALID;
                case EXPIRED -> PlaceSelectionProofUseCase.Code.PROOF_EXPIRED;
                case UNAVAILABLE -> PlaceSelectionProofUseCase.Code.UNAVAILABLE;
            }));
        }
        var expired=service("카페무네","서울 용산구 청파로45길 3").withManualSourceAuthority((o,j,r,b)->
            new ManualSourceAuthority.Resolved(new ManualSourceAuthority.Source(URL,"INSTAGRAM","REEL",null),new ManualSourceAuthority.Reference(SNAPSHOT,new byte[32],new byte[32],new byte[32]),new ManualSourceAuthority.Binding(JOB,1,new byte[32],NOW),List.of("pc-1")),()->true);
        assertThat(expired.compose(command(OWNER,URL,null,List.of(selection(JOB,1,"pc-1"))))).isEqualTo(new PlaceSelectionProofUseCase.Rejected(PlaceSelectionProofUseCase.Code.PROOF_EXPIRED));
        ready.set(false);var old=service("카페무네","서울 용산구 청파로45길 3");
        assertThat(old.compose(command(OWNER,URL,null,List.of(new PlaceSelectionProofUseCase.Selection("MANUAL",ID))))).isInstanceOf(PlaceSelectionProofUseCase.Response.class);
    }
    static VerifiedPlaceSaveHandoff.SelectedCandidate automatic(String provider) {
        return new VerifiedPlaceSaveHandoff.SelectedCandidate("pc-1","카페무네","pc-1:kakao:"+provider,"KAKAO",provider,"카페무네",null,null,null,null,
            null,"서울 용산구 청파로45길 3",BigDecimal.ONE,BigDecimal.ONE,"https://place.map.kakao.com/"+provider,1,"NOT_CONSTRAINED","AUTO_CONTEXT",REF,NOW-20);
    }
    @Test void manualHandoffRejectsEveryPartialTuple() {
        for(int mask=1;mask<7;mask++) { final int value=mask;
            assertThatThrownBy(()->new VerifiedPlaceSaveHandoff.SelectedCandidate((value&1)>0?"pc-1":null,(value&2)>0?"카페무네":null,ID,"KAKAO","123","카페무네",null,null,null,null,null,null,BigDecimal.ONE,BigDecimal.ONE,"https://place.map.kakao.com/123",1,"NOT_CONSTRAINED","MANUAL_USER_SELECTED",(value&4)>0?REF:null,NOW)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
