package com.pinpop.placeresolution.application.service.proof;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.service.NaverCandidateFactory;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NaverDurablePresentationTest {
    private static final UUID OWNER=UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID EPOCH=UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final String URL="https://www.instagram.com/p/ABCDE/";
    @Test void newDurableResultsUseTheSameThreeTagDisplayContractAsExistingReaders() {
        var response=mock(NaverPlaceCandidateResolutionResponse.class);
        var context=mock(PlaceCandidateResolutionResponseV3.ContextExtraction.class);
        var document=mock(PlaceCandidateResolutionResponseV3.SourceDocument.class);
        var presentation=mock(PlaceCandidateResolutionResponseV3.SourcePresentation.class);
        when(response.status()).thenReturn("READY");when(response.contextExtraction()).thenReturn(context);
        when(context.status()).thenReturn(PlaceCandidateResolutionResponseV3.ContextExtractionStatus.SUCCEEDED);
        when(response.document()).thenReturn(document);when(document.sourceUrl()).thenReturn(URL);
        when(document.resolvedContentType()).thenReturn(PlaceCandidateResolutionResponse.ResolvedContentType.POST);
        when(response.places()).thenReturn(List.of());when(response.sourcePresentation()).thenReturn(presentation);
        when(response.recovery()).thenReturn(new PlaceCandidateResolutionResponseV4.Recovery("NONE","NONE"));
        when(presentation.title()).thenReturn("일글책");
        var tags=List.of("대구","독립서점","카페","대구신상카페").stream().map(text->{
            var tag=mock(PlaceCandidateResolutionResponseV3.SourceTag.class);when(tag.text()).thenReturn(text);return tag;
        }).toList();when(presentation.tags()).thenReturn(tags);
        var service=new NaverDurableSourceService(mock(NeutralPlaceAccessUseCase.class),()->null,Clock.systemUTC());
        var prepared=new PrepareNaverPlaceCandidatesUseCase.Prepared(new ResolveNaverPlaceCandidatesUseCase.Resolved(response),List.of(),null,List.of());
        var encoded=service.encode(EPOCH,prepared);
        assertThat(service.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE).selection().source().tags()).containsExactly("대구","독립서점","카페");
    }
    @Test void existingFourTagResultsAreBoundedOnReadWithoutRewritingStoredBytesOrIssuingAProof() {
        var access=mock(NeutralPlaceAccessUseCase.class);
        var proof=mock(NaverSelectionProofUseCase.class);
        var service=new NaverDurableSourceService(access,proof,Clock.systemUTC());
        var source=new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",URL,"POST",null,"일글책",List.of("대구","독립서점","카페","대구신상카페"));
        var selection=new NaverPlaceSelection(source,List.of(),new PlaceCandidateResolutionResponseV4.Recovery("NONE","NONE"),null);
        var value=new NaverDurableSourceUseCase.Durable(EPOCH,selection,new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null),List.of(),List.of(),null);
        byte[] original=RecoveryJson.encode(value,262144),frozen=original.clone();
        var projected=service.project(OWNER,UUID.randomUUID(),1,"a".repeat(64),Instant.now().plusSeconds(3600),EPOCH,original,Long.MAX_VALUE);
        assertThat(((Map<?,?>)projected.selection().get("source")).get("tags")).isEqualTo(List.of("대구","독립서점","카페"));
        assertThat(original).isEqualTo(frozen);
        assertThat(RecoveryJson.encode(service.open(OWNER,EPOCH,original,Long.MAX_VALUE),262144)).isEqualTo(frozen);
        verifyNoInteractions(proof);
    }
    @Test void readProjectionUsesUnicodeLengthsAndNeverMutatesTheDurableMetadata() {
        var service=new NaverDurableSourceService(mock(NeutralPlaceAccessUseCase.class),()->null,Clock.systemUTC());
        var source=new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",URL,"POST",null,"가".repeat(201),List.of("카페","카페"," ","가".repeat(31),"😀".repeat(30),"대구","신상"));
        var value=new NaverDurableSourceUseCase.Durable(EPOCH,new NaverPlaceSelection(source,List.of(),new PlaceCandidateResolutionResponseV4.Recovery("NONE","NONE"),null),new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null),List.of(),List.of(),null);
        var bytes=RecoveryJson.encode(value,262144);
        var projected=service.project(OWNER,UUID.randomUUID(),1,"b".repeat(64),Instant.now().plusSeconds(3600),EPOCH,bytes,Long.MAX_VALUE);
        var shown=(Map<?,?>)projected.selection().get("source");
        assertThat(shown.get("title")).isEqualTo("공유한 장소");
        assertThat(shown.get("tags")).isEqualTo(List.of("카페","😀".repeat(30),"대구"));
        assertThat(service.open(OWNER,EPOCH,bytes,Long.MAX_VALUE).selection().source()).isEqualTo(source);
    }

    @Test void newOcrResultsSummarizeAllRowsAndPreserveIncompleteAndSearchPrecedence() {
        var none=PlaceCandidateResolutionResponseV4.Recovery.NONE;
        var select=new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT","SELECT");
        var search=new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT","SEARCH");
        var incomplete=new PlaceCandidateResolutionResponseV4.Recovery("SOURCE_INCOMPLETE","SEARCH");
        var empty=new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND","SEARCH");
        for (var test : List.of(
                new RecoveryCase(none,null,select,2,select),
                new RecoveryCase(none,null,none,1,none),
                new RecoveryCase(none,none,select,2,select),
                new RecoveryCase(select,select,none,1,select),
                new RecoveryCase(incomplete,null,select,2,incomplete),
                new RecoveryCase(none,incomplete,select,2,incomplete),
                new RecoveryCase(none,search,select,2,search),
                new RecoveryCase(empty,empty,none,1,none))) {
            var service=new NaverDurableSourceService(mock(NeutralPlaceAccessUseCase.class),()->null,Clock.systemUTC());
            var caption=test.caption()==null?null:sample(1,test.caption(),test.caption().equals(none)?1:test.caption().equals(select)?2:0);
            var ocr=sample(caption==null?1:2,test.ocr(),test.candidates());
            var source=new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null);
            var projection=new PrepareNaverPlaceCandidatesUseCase.SourceProjection(source,null,
                    caption==null?List.of():List.of(captionPlace(caption.entry())),"SUCCEEDED","READY",null,false,List.of(),test.original(),null);
            var observations=new ArrayList<NaverSelectionProofUseCase.Observed>();
            if(caption!=null)observations.addAll(caption.observations());observations.addAll(ocr.observations());
            var snapshot=caption==null?null:new VerifiedPlaceSaveHandoff.SourceContextReference(UUID.randomUUID(),new byte[32],new byte[32],new byte[32]);
            var prepared=new PrepareNaverPlaceCandidatesUseCase.Prepared(null,observations,snapshot,List.of(),projection,List.of(ocr.entry()),List.of());
            var encoded=service.encode(EPOCH,prepared);
            var stored=service.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);
            assertThat(stored.selection().recovery()).as("%s",test).isEqualTo(test.expected());
            assertThat(stored.selection().places().getLast()).isEqualTo(ocr.entry());
            assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.IDENTITY_REVIEW);
        }
    }

    @Test void oldOcrProjectionChangesOnlyDisplayRecoveryAndPreservesProofInventoryAndOriginalBytes() {
        var select=new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT","SELECT");
        var sample=sample(1,select,2);
        var selection=new NaverPlaceSelection(new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",URL,"POST",null,"합성 장소",List.of()),
                List.of(sample.entry()),PlaceCandidateResolutionResponseV4.Recovery.NONE,null);
        var value=new NaverDurableSourceUseCase.PhotoDurable(EPOCH,selection,new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null),
                sample.observations(),List.of(),null,NaverDurableSourceUseCase.PHOTO_SCHEMA,List.of());
        var proof=mock(NaverSelectionProofUseCase.class);
        var expiry=Instant.now().plusSeconds(600);
        when(proof.issue(any(),anyLong())).thenReturn(new NaverSelectionProofUseCase.Issued("unchanged-proof",List.of(),expiry));
        var service=new NaverDurableSourceService(mock(NeutralPlaceAccessUseCase.class),proof,Clock.systemUTC());
        byte[] bytes=RecoveryJson.encode(value,262144),frozen=bytes.clone();UUID job=UUID.randomUUID();String digest="a".repeat(64);
        var projected=service.project(OWNER,job,7,digest,expiry,EPOCH,bytes,Long.MAX_VALUE);
        assertThat(projected.selection().get("recovery")).isEqualTo(Map.of("reason","NEEDS_USER_INPUT","nextAction","SELECT"));
        assertThat(projected.selection().get("places")).isEqualTo(RecoveryJson.parse(bytes,262144).object().get("selection") instanceof Map<?,?> raw?raw.get("places"):null);
        assertThat(bytes).isEqualTo(frozen);
        assertThat(RecoveryJson.encode(service.open(OWNER,EPOCH,bytes,Long.MAX_VALUE),262144)).isEqualTo(frozen);
        var inventory=org.mockito.ArgumentCaptor.forClass(NaverSelectionProofUseCase.Inventory.class);
        verify(proof).issue(inventory.capture(),anyLong());
        assertThat(inventory.getValue().candidates()).isEqualTo(sample.observations());
        assertThat(inventory.getValue().sourceBinding()).isEqualTo(new NaverSelectionProofUseCase.SourceBinding(job,7,digest,expiry));
    }

    @Test void captionOnlyV2ResultsDoNotAdoptOcrRecoveryRules() {
        var sample=sample(1,new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT","SELECT"),2);
        var selection=new NaverPlaceSelection(new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",URL,"POST",null,"합성 장소",List.of()),
                List.of(sample.entry()),PlaceCandidateResolutionResponseV4.Recovery.NONE,null);
        var value=new NaverDurableSourceUseCase.Durable(EPOCH,selection,new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null),sample.observations(),List.of(),null);
        var proof=mock(NaverSelectionProofUseCase.class);var expiry=Instant.now().plusSeconds(600);
        when(proof.issue(any(),anyLong())).thenReturn(new NaverSelectionProofUseCase.Issued("unchanged-proof",List.of(),expiry));
        var service=new NaverDurableSourceService(mock(NeutralPlaceAccessUseCase.class),proof,Clock.systemUTC());
        var bytes=RecoveryJson.encode(value,262144);
        assertThat(service.project(OWNER,UUID.randomUUID(),1,"a".repeat(64),expiry,EPOCH,bytes,Long.MAX_VALUE).selection().get("recovery"))
                .isEqualTo(Map.of("reason","NONE","nextAction","NONE"));
        assertThat(RecoveryJson.encode(service.open(OWNER,EPOCH,bytes,Long.MAX_VALUE),262144)).isEqualTo(bytes);
    }

    private record RecoveryCase(PlaceCandidateResolutionResponseV4.Recovery original,PlaceCandidateResolutionResponseV4.Recovery caption,
            PlaceCandidateResolutionResponseV4.Recovery ocr,int candidates,PlaceCandidateResolutionResponseV4.Recovery expected) { }
    private record Sample(NaverPlaceSelection.Entry entry,List<NaverSelectionProofUseCase.Observed> observations) { }
    private static Sample sample(int ordinal,PlaceCandidateResolutionResponseV4.Recovery recovery,int count) {
        var observations=new ArrayList<NaverSelectionProofUseCase.Observed>();var candidates=new ArrayList<NaverPlaceCandidate>();String entry="pc-"+ordinal;
        for(int i=1;i<=count;i++) {
            var observed=NaverCandidateFactory.observation(new PlaceDiscovery.Place("합성카페","서울 성동구 합성로 "+i,null,"카페",null,null,null,null),
                    NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,Instant.now());
            var floor=new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED);
            var rights=new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,"synthetic","a".repeat(64),NaverCandidateFactory.fields(observed),Instant.now().plusSeconds(600),Instant.now().plusSeconds(1200));
            String id=entry+":naver:"+i;
            observations.add(new NaverSelectionProofUseCase.Observed(id,entry,observed,NaverPlaceCandidate.Match.MATCHED,floor,
                    NaverPlaceCandidate.IdentitySelection.NEW,null,null,0,"b".repeat(64),List.of(rights)));
            candidates.add(NaverCandidateFactory.candidate(id,entry,observed,NaverPlaceCandidate.Match.MATCHED,floor,
                    new NaverCandidateAuthorityUseCase.Decision(NaverPlaceCandidate.IdentitySelection.NEW,null,null,0,List.of(),"b".repeat(64)),"synthetic",EPOCH));
        }
        boolean incomplete="SOURCE_INCOMPLETE".equals(recovery.reason());
        var status=incomplete?NaverPlaceLookup.Status.SOURCE_INCOMPLETE:count==0?NaverPlaceLookup.Status.NO_CANDIDATE:count==1?NaverPlaceLookup.Status.SINGLE_CANDIDATE:NaverPlaceLookup.Status.AMBIGUOUS;
        var lookup=new NaverPlaceCandidateResolutionResponse.Lookup(status,incomplete?NaverPlaceLookup.Reason.QUERY_TOO_LONG:count==0?NaverPlaceLookup.Reason.PROVIDER_ZERO_RESULTS:null,List.of(),false,count,count,0,
                "korean-admin-region-v2",new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,0,0,0,0,0),count>0,candidates,null);
        var missing=new QualityPlaceSelection.Field(null,List.of());
        return new Sample(new NaverPlaceSelection.Entry(entry,new QualityPlaceSelection.Field("합성카페",List.of()),missing,missing,missing,missing,null,
                PlaceCandidateResolutionResponse.RegionStatus.MISSING,lookup,"NAMED",recovery,null),observations);
    }
    private static NaverPlaceCandidateResolutionResponse.Place captionPlace(NaverPlaceSelection.Entry row) {
        var place=mock(NaverPlaceCandidateResolutionResponse.Place.class);var name=mock(PlaceCandidateResolutionResponse.NullableStringField.class);
        when(name.value()).thenReturn(row.placeName().value());
        var missing=new PlaceCandidateResolutionResponse.NullableStringField(null,null,List.of());
        when(place.placeContextId()).thenReturn(row.placeContextId());when(place.placeName()).thenReturn(name);
        when(place.branchHint()).thenReturn(missing);when(place.regionHint()).thenReturn(missing);when(place.addressHint()).thenReturn(missing);when(place.contextHint()).thenReturn(missing);
        when(place.lookup()).thenReturn(row.lookup());when(place.identityKind()).thenReturn("NAMED");when(place.recovery()).thenReturn(row.recovery());
        when(place.regionStatus()).thenReturn(row.regionStatus());return place;
    }
}
