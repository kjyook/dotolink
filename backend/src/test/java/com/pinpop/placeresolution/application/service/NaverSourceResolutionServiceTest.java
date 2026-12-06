package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic;
import com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService;
import com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV3;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import com.pinpop.providerconcurrency.application.port.in.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import tools.jackson.databind.json.JsonMapper;

public class NaverSourceResolutionServiceTest {
    static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID();static final Instant NOW=Instant.parse("2026-10-15T00:00:00Z");
    static final Clock CLOCK=Clock.fixed(NOW,ZoneOffset.UTC);static final String URL="https://www.instagram.com/p/NaverSource1/";
    @Test void confirmationIsPersistedReadBackAndNeverAutomaticallySaved() {
      for (var origin : List.of(PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST,
              PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE)) {
        var h=new Harness("성수 샤론","성수 샤론",null,null,null,null);
        h.origin=origin;
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any()))
                .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("샤론 성수","서울 성동구 왕십리로 10",null,"카페",null,null,null,null)),List.of(),1,0,null));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
        var row=prepared.projection().places().getFirst();
        assertThat(row.recovery().reason()).isEqualTo("NEEDS_USER_INPUT");
        assertThat(row.lookup().candidates().getFirst().candidateId()).isEqualTo("pc-1:naver:confirmation:1");
        assertThat(row.lookup().candidates().getFirst().regionMatch()).isEqualTo(NaverPlaceCandidate.Match.UNVERIFIABLE);
        var durable=new NaverDurableSourceService(h.access,()->null,CLOCK);
        var encoded=durable.encode(EPOCH,prepared);
        assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.IDENTITY_REVIEW);
        assertThat(durable.supportsCurrent(encoded.payload())).isTrue();
        var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);
        assertThat(opened.schemaVersion()).isEqualTo(NaverDurableSourceUseCase.CONFIRMATION_SCHEMA);
        assertThat(opened.confirmations()).hasSize(1);
        assertThat(opened.confirmations().getFirst().originalRank()).isOne();
        assertThatThrownBy(()->durable.automaticSelection(OWNER,UUID.randomUUID(),1,"a".repeat(64),NOW.plusSeconds(60),EPOCH,encoded.payload(),Long.MAX_VALUE))
                .isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
    }
      }
    @Test void copiedBuildingPrefixCannotHideActualOwnedFloorOrUnitConflicts() {
        String building="서울 성동구 뚝섬로7길 6";
        for(String suffix:List.of(" 2층","\n2층"," 2층 205호","\n2층\n205호"))
            for(boolean match:List.of(true,false)) {
                String actual=building+suffix;
                String model = suffix.contains("호") ? actual.substring(0, actual.indexOf("2층") + "2층".length()) : building;
                var h=new Harness("사운드프로바이더\n📍"+actual,"사운드프로바이더",model,null,null,null);
                String local=building+(suffix.contains("호") ? " 2층 "+(match?"205호":"206호") : match?" 2층":" 3층");
                when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(model),anyLong(),any()))
                        .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("사운드프로바이더",local,null,"카페",null,null,null,null)),List.of(),1,0,null));
                var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
                var encoded=new NaverDurableSourceService(h.access,()->null,CLOCK).encode(EPOCH,prepared);
                assertThat(encoded.autoSaveDecision()==NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE)
                        .as("suffix=%s match=%s",suffix,match).isEqualTo(match);
            }
    }
    @Test void blankAndMarkerLinesAllowPreparationWithoutHidingActualAddressConflicts() {
        String name = "테스트 카페";
        String building = "서울 성동구 뚝섬로7길 6";
        for (String differences : List.of("", "서울 성동구 뚝섬로7길 8 2층 205호",
                building + " 3층 205호", building + " 2층 206호")) {
            var h = new Harness(name + "\n\n\u00a0\u3000\n\u00a0📍\u00a0주소：\u202f\n주소:\n📍\n\t\n"
                    + differences, name, null, null, null, null);
            when(h.dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), isNull(), anyLong(), any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name, building + " 2층 205호",
                            null, "카페", null, null, null, null)), List.of(), 1, 0, null));
            var prepared = h.service.prepareNaver(OWNER, EPOCH, command());
            assertThat(prepared.projection().places()).singleElement().satisfies(row ->
                    assertThat(row.lookup().candidates()).hasSize(1));
            var encoded = new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, prepared);
            assertThat(encoded.autoSaveDecision() == NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE)
                    .as("caption address: %s", differences).isEqualTo(differences.isEmpty());
        }
    }

    @Test void aClippedQuoteStillAllowsTheActualAddressButNotADifferentProviderBuilding() {
        String name = "테스트카페", road = "뚝섬로7길";
        var suffixes = Map.of("0", "0", "-2", "-2", " - 2", "-2", "\u00a0-\u202f2", "-2",
                "０", "0", "－２", "-2", "−2", "-2", "-２", "-2");
        for (String region : List.of("서울 성동구 ", "성동구 ", "")) {
            String quoted = region + road + " 6";
            for (var suffix : suffixes.entrySet()) {
                for (boolean correctBuilding : List.of(true, false)) {
                    String local = "서울 성동구 " + road + " 6" + (correctBuilding ? suffix.getValue() : "");
                    var h = new Harness(name + "\n" + quoted + suffix.getKey(), name, quoted, null, null, null);
                    when(h.dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), any(), anyLong(), any()))
                            .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name, local,
                                    null, "카페", null, null, null, null)), List.of(), 1, 0, null));

                    var prepared = h.service.prepareNaver(OWNER, EPOCH, command());
                    verify(h.dispatcher).dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), isNull(), anyLong(), any());
                    var decision = new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, prepared).autoSaveDecision();
                    assertThat(decision == NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE)
                            .as("original address %s%s and provider address %s", quoted, suffix.getKey(), local)
                            .isEqualTo(correctBuilding);
                }
            }
        }
    }

    @Test void fullwidthQualifiersStillRequireTheObservedFloorAndUnit() {
        String name = "테스트카페", building = "서울 성동구 뚝섬로7길 6";
        for (String localSuffix : List.of(" 2층 205호", " 3층 205호", " 2층 206호")) {
            var h = new Harness(name + "\n" + building + "\n２층\n２０５호", name, building, null, null, null);
            when(h.dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), eq(building), anyLong(), any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name, building + localSuffix,
                            null, "카페", null, null, null, null)), List.of(), 1, 0, null));

            var prepared = h.service.prepareNaver(OWNER, EPOCH, command());
            var decision = new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, prepared).autoSaveDecision();
            assertThat(decision == NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE)
                    .as("provider qualifiers %s", localSuffix).isEqualTo(localSuffix.equals(" 2층 205호"));
        }
    }

    @Test void clippedStreetOnlyQuoteStillChecksTheStatedFloorAndUnit() {
        String name = "테스트카페", quoted = "뚝섬로7길 6";
        for (String localSuffix : List.of(" 2층 205호", " 3층 205호", " 2층 206호")) {
            var h = new Harness(name + "\n" + quoted + "−2\n２층\n２０５호", name, quoted, null, null, null);
            when(h.dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), isNull(), anyLong(), any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name,
                            "서울 성동구 뚝섬로7길 6-2" + localSuffix, null, "카페", null, null, null, null)),
                            List.of(), 1, 0, null));
            var prepared = h.service.prepareNaver(OWNER, EPOCH, command());
            var decision = new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, prepared).autoSaveDecision();
            assertThat(decision == NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE)
                    .as("street-only address and provider qualifiers %s", localSuffix)
                    .isEqualTo(localSuffix.equals(" 2층 205호"));
        }
    }

    @Test void roadNameSpacingKeepsTheActualBuildingEligibleWithOrWithoutAnAdministrativePrefix() {
        String name = "테스트카페";
        for (String prefix : List.of("서울 성동구 ", "성동구 ", "")) {
            for (String numberRoad : List.of("7길", "7번길")) {
                String spaced = prefix + "뚝섬로\u00a0" + numberRoad;
                String providerStreet = "서울 성동구 뚝섬로" + numberRoad;
                for (String providerSuffix : List.of(" 60 2층", " 6 2층", " 60 3층")) {
                    var h = new Harness(name + "\n" + spaced + " 60 2층", name, spaced + " 6", null, null, null);
                    when(h.dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), isNull(), anyLong(), any()))
                            .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name,
                                    providerStreet + providerSuffix, null, "카페", null, null, null, null)),
                                    List.of(), 1, 0, null));
                    var result = h.service.prepareNaver(OWNER, EPOCH, command());
                    var decision = new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, result).autoSaveDecision();
                    assertThat(decision == NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE)
                            .as("caption street %s and provider suffix %s", spaced, providerSuffix)
                            .isEqualTo(providerSuffix.equals(" 60 2층"));
                }
            }
        }
    }

    @Test void observedDifferentBuildingAndSplitCaptionFloorCannotAutoSave() {
        for(boolean split:List.of(false,true)) for(boolean match:List.of(false,true)) {
            String copied=split?"서울 성동구\n뚝섬로7길 6":"서울 성동구 뚝섬로7길 6";
            String caption="사운드프로바이더\n📍"+copied+(split?"\n2층":"");
            String local=split?"서울 성동구 뚝섬로7길 6 "+(match?"2층":"3층")
                    :"서울 성동구 뚝섬로7길 "+(match?"6":"8");
            var h=new Harness(caption,"사운드프로바이더",copied,null,null,null);
            when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(copied),anyLong(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("사운드프로바이더",local,null,"카페",null,null,null,null)),List.of(),1,0,null));
            var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
            var encoded=new NaverDurableSourceService(h.access,()->null,CLOCK).encode(EPOCH,prepared);
            assertThat(encoded.autoSaveDecision()==NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE)
                    .as("split=%s match=%s decision=%s missing=%s rows=%s",split,match,encoded.autoSaveDecision(),prepared.projection().incompletePlaceCoverage(),prepared.projection().places()).isEqualTo(match);
        }
    }
    @Test void omittedAdministrativeLevelIsNotAConflictingBuildingButDifferentNumberStillIs() {
        String copied="서울 뚝섬로7길 6";
        for(boolean match:List.of(false,true)) {
            var h=new Harness("사운드프로바이더\n📍"+copied,"사운드프로바이더",copied,null,null,null);
            when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(copied),anyLong(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("사운드프로바이더",
                            "서울 성동구 뚝섬로7길 "+(match?"6":"8"),null,"카페",null,null,null,null)),List.of(),1,0,null));
            var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
            assertThat(new NaverDurableSourceService(h.access,()->null,CLOCK).encode(EPOCH,prepared).autoSaveDecision()
                    ==NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE).isEqualTo(match);
        }
    }
    @Test void unlocatedAddressAloneDoesNotBlockAValidUniqueNameButRealConflictsStillDo() {
        for(boolean conflict:List.of(false,true)) for(String missing:Arrays.asList(null,"원문에 없는 주소")) {
            String caption="사운드프로바이더"+(conflict ? "\n📍부산 해운대구 해운대로 20" : "");
            var h=new Harness(caption,"사운드프로바이더",missing,null,null,null);
            when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("사운드프로바이더","서울 성동구 뚝섬로7길 6 2층",null,"카페",null,null,null,null)),List.of(),1,0,null));
            var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
            var encoded=new NaverDurableSourceService(h.access,()->null,CLOCK).encode(EPOCH,prepared);
            if(conflict) assertThat(encoded.autoSaveDecision()).isNotEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
            else assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        }
    }
    @Test void actualDifferentBranchRequiresReviewButProviderOmissionDoesNot() {
        for(String observed:List.of("샘플 성수점","샘플 강남점","샘플")) {
            var h=new Harness("샘플 성수점","샘플",null,null,null,null,List.of(),
                    Map.of("status","NOT_STATED_FOR_PLACE","ambiguousEvidenceQuotes",List.of()),"성수점");
            when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(observed,"서울 성동구 성수이로 10",null,"카페",null,null,null,null)),List.of(),1,0,null));
            var encoded=new NaverDurableSourceService(h.access,()->null,CLOCK).encode(EPOCH,h.service.prepareNaver(OWNER,EPOCH,command()));
            if(observed.endsWith("강남점"))assertThat(encoded.autoSaveDecision()).isNotEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
            else assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        }
    }
    @Test void partialSourceAndDeadlineAfterRetainedCandidateHaveDifferentHttpOutcomes() throws Exception {
        for(boolean deadline:List.of(false,true)) {
            String address="대구 중구 달구벌대로 2109-17";
            var h=new Harness("#키츠네\n"+address+"\n#감성카페", "키츠네",address,null,null,null,
                List.of(Map.of("type","THEME","text","#감성카페","evidenceQuote","#감성카페")));
            when(h.pipeline.sourceFeatureEnabled()).thenReturn(true);when(h.pipeline.sourceRuntimeReady()).thenReturn(true);
            when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(address),anyLong(),any()))
                .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("키츠네",address,null,"카페",null,null,null,null)),List.of(),1,0,null));
            when(h.identities.inspect(any(),any(),any(),any(),anyLong())).thenAnswer(i->{
                h.cancelled.set(deadline);
                return new NaverCandidateAuthorityUseCase.Decision(NaverPlaceCandidate.IdentitySelection.NEW,null,null,0,List.of(),"b".repeat(64));
            });
            var decoder=new com.pinpop.placeresolution.api.PlaceResolutionRequestDecoder(
                new com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader(),raw->new ValidatePlaceResolutionUrlUseCase.Accepted(raw));
            var admission=mock(com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission.class,RETURNS_DEEP_STUBS);
            var controller=new com.pinpop.placeresolution.api.NaverPlaceCandidateResolutionController(Optional.of(h.service),decoder,
                new com.pinpop.placeresolution.api.PlaceResolutionHttpRequestContextFactory(),admission,authentication->OWNER);
            var request=new org.springframework.mock.web.MockHttpServletRequest();request.setContentType("application/json");
            request.setContent(("{\"url\":\""+URL+"\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var response=(org.springframework.http.ResponseEntity<?>)controller.resolve(request,null).getCallable().call();
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            var json=JsonMapper.builder().build().readTree((byte[])response.getBody());
            assertThat(json.get("status").asString()).isEqualTo("PARTIAL");
            assertThat(json.get("retryable").asBoolean()).isEqualTo(deadline);
            assertThat(json.get("lookupDiagnostic").isNull()).isTrue();
            assertThat(json.get("places").get(0).get("lookup").get("retainedCount").asInt()).isOne();
            assertThat(((HttpOutcome)response).httpOutcome()).isEqualTo(deadline?HttpOutcome.Result.BAD:HttpOutcome.Result.GOOD);
        }
    }
    @Test void actualPublicV6FinalPassAndAddressOnlyCountersFeedTheSharedConsumer() throws Exception {
        String address="대구 중구 동성로12길 82";
        var named=new Harness("프로토콜 "+address,"프로토콜",address,null,null,null);
        var namedPlaces=java.util.stream.IntStream.rangeClosed(1,5).mapToObj(n->new PlaceDiscovery.Place(
                "프로토콜 "+n,address,null,"카페",null,null,null,null)).toList();
        when(named.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(address),anyLong(),any()))
                .thenReturn(new PlaceDiscovery.Delivered(List.of(),List.of(),0,0,null),new PlaceDiscovery.Delivered(namedPlaces,List.of(),5,0,null));
        var namedResponse=((ResolveNaverPlaceCandidatesUseCase.Resolved)named.service.resolveNaver(OWNER,command())).response();
        assertThat(namedResponse.places().getFirst().lookup().observedCount()).isEqualTo(5);
        assertThat(namedResponse.places().getFirst().lookup().retainedCount()).isEqualTo(5);
        verify(named.dispatcher,times(2)).dispatch(any(),any(),anyString(),nullable(String.class),anyLong(),any());
        var onlyAddress=new Harness("① "+address,null,address,null,null,null);
        var discovered=List.of("첫카페","둘카페","셋카페").stream().map(n->new PlaceDiscovery.Place(n,address,null,"카페",null,null,null,null)).toList();
        when(onlyAddress.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),eq(address),eq(address),anyLong(),any()))
                .thenReturn(new PlaceDiscovery.Delivered(discovered,List.of(),3,0,null));
        when(onlyAddress.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any()))
                .thenAnswer(invocation->{String name=((String)invocation.getArgument(2)).split(" ")[0];
                    var rows=java.util.stream.IntStream.rangeClosed(1,5).mapToObj(n->new PlaceDiscovery.Place(name+" "+n,address,null,"카페",null,null,null,null)).toList();
                    return new PlaceDiscovery.Delivered(rows,List.of(),5,0,null);});
        var addressResponse=((ResolveNaverPlaceCandidatesUseCase.Resolved)onlyAddress.service.resolveNaver(OWNER,command())).response();
        var lookup=addressResponse.places().getFirst().lookup();
        assertThat(lookup.observedCount()).isEqualTo(15);assertThat(lookup.retainedCount()).isEqualTo(5);
        assertThat(lookup.rejectedCount()).isEqualTo(10);assertThat(lookup.rejectionReasonCounts().total()).isEqualTo(10);
        var output=java.nio.file.Path.of("build/test-output/naver-source-recovery-v6.json");java.nio.file.Files.createDirectories(output.getParent());
        java.nio.file.Files.write(output,JsonMapper.builder().build().writeValueAsBytes(Map.of("named",namedResponse,"addressOnly",addressResponse)));
    }
    @Test void forbiddenOptionalTagDoesNotPoisonThePublicOrDurableNamedPlace() {
        String name="키츠네",address="대구 중구 달구벌대로 2109-17";
        String caption="#키츠네\n"+address+"\n#감성카페 조용한공간";
        var h=new Harness(caption,name,address,null,null,null,List.of(
                Map.of("type","THEME","text","#감성카페","evidenceQuote","#감성카페"),
                Map.of("type","THEME","text","조용한공간","evidenceQuote","조용한공간")));
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(address),anyLong(),any()))
                .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name,address,null,"카페",null,null,null,null)),List.of(),1,0,null));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
        // The dropped optional field is honestly PARTIAL; durable usable places are READY.
        assertThat(prepared.projection().status()).isEqualTo("PARTIAL");
        assertThat(prepared.projection().sourcePresentation().tags()).extracting(PlaceCandidateResolutionResponseV3.SourceTag::text)
                .containsExactly("조용한공간");
        assertThat(prepared.projection().places().getFirst().placeName().value()).isEqualTo(name);
        assertThat(prepared.projection().places().getFirst().addressHint().value()).isEqualTo(address);
        var durable=new NaverDurableSourceService(h.access,()->null,CLOCK);
        var encoded=durable.encode(EPOCH,prepared);
        assertThat(encoded.outcome()).isEqualTo("READY");
        assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        h.origin=PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE;
        assertThat(durable.encode(EPOCH,h.service.prepareNaver(OWNER,EPOCH,command())).autoSaveDecision())
                .isEqualTo(encoded.autoSaveDecision());
        h.cancelled.set(true);
        assertThat(durable.encode(EPOCH,h.service.prepareNaver(OWNER,EPOCH,command())).autoSaveDecision())
                .isNotEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);
        assertThat(opened.selection().source().tags()).containsExactly("조용한공간");
        assertThat(opened.selection().places().getFirst().lookup().candidates()).singleElement()
                .satisfies(c -> assertThat(c.name()).isEqualTo(name));
    }
    @Test void collectionRegionAndOptionalWarningsDoNotVetoCompleteNamedPlacesWithOrWithoutAddress() {
        String name="키츠네", address="대구 중구 달구벌대로 2109-17";
        for (boolean hasAddress : List.of(false,true)) for (boolean optionalWarning : List.of(false,true)) {
            var h=new Harness("📍"+name+"\n"+(hasAddress?address:""),name,hasAddress?address:null,null,
                    "부산광역시",null,optionalWarning
                    ? List.of(Map.of("type","THEME","text","없는 태그","evidenceQuote","없는 인용")) : List.of());
            when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name,address,null,"카페",null,null,null,null)),List.of(),1,0,null));
            var durable=new NaverDurableSourceService(h.access,()->null,CLOCK);
            for (var origin : List.of(PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST,
                    PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE)) {
                h.origin=origin;
                var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
                assertThat(prepared.projection().contextStatus()).isEqualTo("PARTIAL");
                assertThat(prepared.projection().verifiedNamedPlaceCoverage()).isTrue();
                var encoded=durable.encode(EPOCH,prepared);
                assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
                var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);
                assertThat(opened.selection().source().tags()).isEmpty();
                assertThat(opened.selection().places()).singleElement().satisfies(row -> {
                    assertThat(row.regionHint().value()).isNull();
                    assertThat(row.lookup().candidates()).singleElement().satisfies(candidate -> {
                        assertThat(candidate.name()).isEqualTo(name);
                        assertThat(candidate.regionMatch()).isIn(NaverPlaceCandidate.Match.MATCHED,NaverPlaceCandidate.Match.NOT_CONSTRAINED);
                    });
                });
            }
        }
    }
    @Test void nonexistentOptionalHintsDoNotRejectConfirmedNameAndActualAddress() {
        String name="키츠네",address="대구 중구 달구벌대로 2109-17";
        var h=new Harness(name+" "+address,name,address,null,"서울 중구","없는 층 정보",List.of());
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(address),anyLong(),any()))
                .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name,address,null,"카페",null,null,null,null)),List.of(),1,0,null));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
        assertThat(prepared.projection().contextStatus()).isEqualTo("PARTIAL");
        assertThat(prepared.projection().places().getFirst().lookup().status()).isEqualTo(NaverPlaceLookup.Status.SINGLE_CANDIDATE);
        assertThat(new NaverDurableSourceService(h.access,()->null,CLOCK).encode(EPOCH,prepared).autoSaveDecision())
                .isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
    }
    @Test void visibleSecondPlaceOrCountCannotBeHiddenByAnOptionalFailure() {
        String name="키츠네",address="대구 중구 달구벌대로 2109-17";
        for (String caption:List.of(
                "대구 카페 2곳\n"+name+"\n"+address,
                "대구 카페 두 곳\n"+name+"\n"+address,
                "성수 데이트 코스 2곳\n"+name+"\n"+address,
                "카페 투어 2곳\n"+name+"\n"+address,
                "카페 산책하며 모은 두 곳\n"+name+"\n"+address,
                "카페만 두 곳\n"+name+"\n"+address,
                "총 2곳\n"+name+"\n"+address,
                "대구 카페 열한 곳\n"+name+"\n"+address,
                "대구 카페 스무 군데\n"+name+"\n"+address,
                name+"\n"+address+"\n두 군데를 소개해요.",
                "1. 📍"+name+"\n"+address+"\n이 글은 카페 2곳을 소개해요.",
                name+"\n"+address+"\n2곳의 카페를 추천해요.",
                name+"\n"+address+"\n카페 2곳, 현재 찾은 카페 1곳.",
                "1. 📍"+name+"\n"+address+"\n2. 둘째 카페 (커피 5,000원)\n대구 중구 동성로12길 82",
                "1. "+name+"\n"+address+"\n2. 📍두번째 카페 5,000원\n대구 중구 동덕로 84-7",
                "📍 "+name+"\n"+address+"\n2. 오츠",
                name+"\n"+address+"\n2. 오츠",
                "1. 📍"+name+"\n"+address+"\n메뉴\n라떼 5,000원\n\n2. 카페 오츠")) {
            var h=new Harness(caption,name,address,null,null,null,
                    List.of(Map.of("type","THEME","text","근거 없는 태그","evidenceQuote","없는 인용")));
            when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(address),anyLong(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name,address,null,"카페",null,null,null,null)),List.of(),1,0,null));
            var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
            assertThat(prepared.projection().contextStatus()).isEqualTo("PARTIAL");
            assertThat(prepared.projection().places()).singleElement().satisfies(row ->
                    assertThat(row.lookup().status()).isEqualTo(NaverPlaceLookup.Status.SINGLE_CANDIDATE));
            assertThat(new NaverDurableSourceService(h.access,()->null,CLOCK).encode(EPOCH,prepared).autoSaveDecision())
                    .isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.PARTIAL_RESULT);
        }
    }
    @Test void readyProjectionWithAKnownMissingPlaceCannotAutoSave() {
        String name = "키츠네", address = "대구 중구 달구벌대로 2109-17";
        for (String rest : List.of("\n두 곳을 소개해요.", "\n📍둘째 카페\n대구 중구 동덕로 84-7",
                "\n2. 둘째 카페\n대구 중구 동덕로 84-7", "\n2. 둘째 카페", "\u28002. 둘째 카페",
                "\n2. 둘째 카페 (커피 5,000원)", "\n2. 둘째 카페 5,000원", "\n2. 카페 오츠", "\n2. 오츠",
                "\n메뉴\n1. 카페 라떼\n\n2. 둘째 카페",
                "\n메뉴\n라떼 5,000원\n\n2. 카페 오츠", "\n메뉴\n1. 카페 라떼\n\n2. 오츠",
                "\n메뉴: 라떼 5,000원\n\n2. 오츠", "\n1. 메뉴: 라떼 5,000원\n\n2. 오츠",
                "\n메뉴\u2800라떼 5,000원\u2800\u28002. 카페 오츠", "\n2. 📍성수역", "\n📍 동성로역\n대구 중구 동덕로 84-7")) {
            for (String heading : List.of("1. 📍", "📍 ", "")) {
                var h = new Harness(heading + name + "\n" + address + rest, name, address, null, null, null);
                stubSingleLocal(h, name, address);
                var prepared = h.service.prepareNaver(OWNER, EPOCH, command());
                assertThat(prepared.projection().status()).isEqualTo("READY");
                assertThat(prepared.projection().places()).singleElement()
                        .satisfies(row -> assertThat(row.lookup().status()).isEqualTo(NaverPlaceLookup.Status.SINGLE_CANDIDATE));
                assertThat(new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, prepared).autoSaveDecision())
                        .as(heading + rest).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.PARTIAL_RESULT);
            }
        }
    }

    @Test void incidentalVenueAmenitiesDoNotBecomeAdditionalPlaces() {
        String name = "키츠네", address = "대구 중구 달구벌대로 2109-17";
        for (String amenity : List.of("주차장 두 곳이 있어요.", "두 곳에 주차장이 있어요.", "화장실 2곳을 소개해요.",
                "총 두 곳에 주차장이 있어요.", "카페 주차장은 총 두 곳이에요.",
                "카페 안에 방이 두 곳 있어요.", "카페 내부에 조용한 공간이 두 곳 있어요.",
                "카페 화장실은 건물 안 두 곳이에요.")) {
            var h = new Harness("1. 📍" + name + "\n" + address + "\n" + amenity, name, address, null, null, null);
            stubSingleLocal(h, name, address);
            var prepared = h.service.prepareNaver(OWNER, EPOCH, command());
            assertThat(prepared.projection().status()).isEqualTo("READY");
            assertThat(new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, prepared).autoSaveDecision())
                    .as(amenity).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        }
    }

    @Test void descriptiveAttributionDoesNotSuppressAutomaticSaveOrExposeAmbiguousText() {
        String name = "키츠네", address = "대구 중구 달구벌대로 2109-17";
        String description = "어느 곳인지 모르겠지만 분위기가 조용하고 따뜻해요";
        var h = new Harness(name + "\n" + address + "\n" + description, name, address, null, null, null, List.of(),
                Map.of("status", "AMBIGUOUS_ATTRIBUTION", "ambiguousEvidenceQuotes", List.of(description)));
        stubSingleLocal(h, name, address);
        var prepared = h.service.prepareNaver(OWNER, EPOCH, command());
        assertThat(prepared.projection().recovery().reason()).isEqualTo("NEEDS_USER_INPUT");
        assertThat(prepared.projection().places().getFirst().sourceInformation()).isNull();
        var encoded = new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, prepared);
        assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        assertThat(new String(encoded.payload(), java.nio.charset.StandardCharsets.UTF_8)).doesNotContain(description);
    }

    private static void stubSingleLocal(Harness h, String name, String address) {
        when(h.dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), eq(address), anyLong(), any()))
                .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name, address, null,
                        "카페", null, null, null, null)), List.of(), 1, 0, null));
    }

    @Test void knownPlaceHeadingAndNumberedMenuDoNotBlockAnOtherwiseConfirmedPlace() {
        String name = "키츠네", address = "대구 중구 달구벌대로 2109-17";
        for (String caption : List.of("상호: " + name,
                "1. 📍" + name + "\n" + address + "\n메뉴\n\n1. 카페 라떼\n2. 케이크 7,000원",
                "1. 📍" + name + "\n" + address + "\n추천 메뉴\n☕ 라떼 5,000원",
                "☕ " + name + "\n📍 대구 중구\n" + address,
                "상호: " + name + "\n📍 성수역",
                "📍 " + name + "\n" + address + "\n1. 아메리카노 4,000원\n\n2. 라떼 5,000원",
                name + "\n" + address + "\n추천 메뉴\n1. 카페 라떼\n2. 케이크",
                name + "\n" + address + "\n1. 분위기가 조용해요\n2. 창가 자리가 예뻐요",
                name + "\n" + address + "\n1. 라떼가 맛있었어요.\n2. 주말에는 웨이팅이 있어요.")) {
            String sourceAddress = caption.contains(address) ? address : null;
            var h = new Harness(caption, name, sourceAddress, null, null, null,
                    List.of(Map.of("type","THEME","text","근거 없는 태그","evidenceQuote","없는 인용")));
            when(h.dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(),
                    nullable(String.class), anyLong(), any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place(name, address, null,
                            "카페", null, null, null, null)), List.of(), 1, 0, null));
            var prepared = h.service.prepareNaver(OWNER, EPOCH, command());
            assertThat(prepared.projection().contextStatus()).isEqualTo("PARTIAL");
            assertThat(new NaverDurableSourceService(h.access, () -> null, CLOCK).encode(EPOCH, prepared).autoSaveDecision())
                    .as(caption).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        }
    }
    @Test void kitsuneExactAddressBecomesOneDurableCandidateWithConsistentRejectionCounts() {
        String address="대구 중구 달구벌대로 2109-17";
        var h=new Harness("키츠네 "+address,"키츠네",address,null,null,null);
        var exact=new PlaceDiscovery.Place("키츠네","대구광역시 중구 달구벌대로 2109-17 1층","대구광역시 중구 덕산동 127-10 1층",null,null,null,null,null);
        var other=new PlaceDiscovery.Place("메종키츠네 더현대 대구","대구광역시 중구 달구벌대로 2077 더현대 대구 5층","대구광역시 중구 계산동2가 200 더현대 대구 5층",null,null,null,null,null);
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),eq(address),anyLong(),any()))
            .thenReturn(new PlaceDiscovery.Delivered(List.of(other,exact),List.of(),2,0,null));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
        var lookup=prepared.projection().places().getFirst().lookup();
        assertThat(lookup.status()).isEqualTo(NaverPlaceLookup.Status.SINGLE_CANDIDATE);
        assertThat(lookup.observedCount()).isEqualTo(2);assertThat(lookup.rejectedCount()).isOne();
        assertThat(lookup.rejectionReasonCounts().total()).isOne();
        var durable=new NaverDurableSourceService(h.access,()->null,CLOCK);
        var encoded=durable.encode(EPOCH,prepared);assertThat(encoded.candidateCount()).isOne();
        var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);
        assertThat(opened.selection().places().getFirst().lookup().candidates()).singleElement()
            .satisfies(candidate->assertThat(candidate.name()).isEqualTo("키츠네"));
        assertThat(opened.observations()).hasSize(1);
    }
    @Test void englishLabelCandidateSurvivesSourceAndDurableProjectionWithItsOriginalIdentity() {
        String address="대구 중구 동덕로 84-7",observedName="이지지 커피(egg coffee)";
        var h=new Harness("이지지커피 "+address,"이지지커피",address,null,null,null);
        var local=new PlaceDiscovery.Place(observedName,address,null,"카페",null,null,null,null);
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("대구 중구 이지지커피"),eq(address),anyLong(),any()))
            .thenReturn(new PlaceDiscovery.Delivered(List.of(local),List.of(),1,0,null));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
        assertThat(prepared.projection().status()).isEqualTo("READY");
        assertThat(prepared.projection().places().getFirst().lookup().candidates()).singleElement()
            .satisfies(candidate->assertThat(candidate.name()).isEqualTo(observedName));
        var durable=new NaverDurableSourceService(h.access,()->null,CLOCK);
        var encoded=durable.encode(EPOCH,prepared);
        assertThat(encoded.outcome()).isEqualTo("READY");
        var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);
        assertThat(opened.selection().places().getFirst().lookup().candidates()).singleElement()
            .satisfies(candidate->assertThat(candidate.name()).isEqualTo(observedName));
        assertThat(opened.observations()).singleElement().satisfies(observed->{
            assertThat(observed.observation().content().name()).isEqualTo(observedName);
            assertThat(observed.observation().observationDigest()).isEqualTo(observed.observation().content().digest());
        });
    }
    @Test void namedExactBuildingProducesVerifiedCandidateWithoutMandatoryChoiceRecovery() {
        var h=new Harness("언덕집 대구 중구 동성로12길 82 교동","언덕집","대구 중구 동성로12길 82","교동",null,null);
        var local=new PlaceDiscovery.Place("언덕집 대구교동점","대구광역시 중구 동성로12길 82 언덕집","대구광역시 중구 공평동 100-1 언덕집",null,null,null,null,null);
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("대구 중구 언덕집"),anyString(),anyLong(),any()))
            .thenReturn(new PlaceDiscovery.Delivered(List.of(local),List.of(),1,0,null));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
        var result=prepared.projection();
        var entry=result.places().getFirst();
        assertThat(entry.lookup().candidates()).singleElement().satisfies(candidate->assertThat(candidate.regionMatch()).isEqualTo(NaverPlaceCandidate.Match.MATCHED));
        assertThat(entry.recovery().reason()).isEqualTo("NONE");
        assertThat(prepared.observations()).singleElement().satisfies(observed->assertThat(observed.regionMatch()).isEqualTo(NaverPlaceCandidate.Match.MATCHED));
        verify(h.dispatcher,times(1)).dispatch(any(),any(),anyString(),nullable(String.class),anyLong(),any());
    }
    @Test void collectionAndEntryEvidenceDriveNamedQueryThenDurableProjectionOmitsCaptionAndProof() {
        var harness=new Harness("대구 지역 카페 모음\n#헤이트커피\n중구 교동 1", "헤이트커피","중구 교동 1",null,"대구",null);
        when(harness.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("중구 헤이트커피"),eq("중구 교동 1"),anyLong(),any())).thenReturn(place());
        var prepared=harness.service.prepareNaver(OWNER,EPOCH,command());var response=prepared.projection();
        assertThat(response.status()).as("context=%s reason=%s rows=%s",response.contextStatus(),response.reasonCode(),response.places().stream().map(p->p.lookup().status()).toList()).isEqualTo("READY");assertThat(response.lookupDiagnostic()).isNull();assertThat(response.places().getFirst().lookup().candidates()).hasSize(1);
        assertThat(response.places().getFirst().effectiveRegion().canonicalProvenance()).isEqualTo("ALIAS_TABLE");
        assertThat(response.places().getFirst().effectiveRegion().displayText()).isEqualTo("대구 중구 교동");
        assertThat(response.warningCodes()).containsExactly(PlaceCandidateResolutionResponse.ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
        var durable=new NaverDurableSourceService(harness.access,()->null,CLOCK);var encoded=durable.encode(EPOCH,prepared);
        assertThat(encoded.outcome()).isEqualTo("READY");assertThat(encoded.failureDiagnostic()).isNull();
        assertThat(new String(encoded.payload(),java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("caption","evidenceQuote","saveProof");
        var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);assertThat(opened.selection().places()).hasSize(1);assertThat(opened.observations().getFirst().observation().content().name()).isEqualTo("헤이트커피");
        verify(harness.pipeline,never()).lookupSourceEntries(any(),anyLong(),any(),anyString(),any());
    }
    @Test void addressWithoutCategoryKeepsPublicSelectionForOneLocalVerifiedHotel() {
        String address="대구 중구 경상감영길 190 2층";
        var harness=new Harness("① "+address,null,address,null,null,null);
        stubAddressLodging(harness, address);
        var prepared=harness.service.prepareNaver(OWNER,EPOCH,command());var r=prepared.projection();
        var entry=r.places().getFirst();assertThat(entry.identityKind()).isEqualTo("ADDRESS_ONLY");assertThat(entry.contextHint().value()).isNull();
        assertThat(entry.lookup().status()).isEqualTo(NaverPlaceLookup.Status.SINGLE_CANDIDATE);assertThat(entry.lookup().diagnostic()).isNull();
        assertThat(entry.recovery()).isEqualTo(new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT"));
        assertThat(entry.lookup().candidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.name()).isEqualTo("찾은 장소");
            assertThat(candidate.libraryCategory()).isEqualTo(NaverPlaceCandidate.LibraryCategory.OTHER);
            assertThat(candidate.providerCategoryRaw()).isEqualTo("숙박>관광호텔");
        });
        assertThat(r.contextStatus()).isEqualTo("SUCCEEDED");assertThat(r.status()).isEqualTo("READY");assertThat(r.lookupDiagnostic()).isNull();
        assertThat(prepared.observations()).hasSize(1);verify(harness.dispatcher,times(2)).dispatch(any(),any(),anyString(),nullable(String.class),anyLong(),any());
        var durable=new NaverDurableSourceService(harness.access,()->null,CLOCK);var encoded=durable.encode(EPOCH,prepared);
        assertThat(encoded.outcome()).isEqualTo("READY");assertThat(encoded.failureDiagnostic()).isNull();
        assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);
        assertThat(opened.selection().places().getFirst().lookup().candidates()).isEqualTo(entry.lookup().candidates());
        assertThat(opened.observations()).hasSize(1);
    }

    @Test void incompleteAddressEvidenceOrAmbiguousAttributionPreservesSelection() {
        String address = "대구 중구 경상감영길 190 2층";
        String ambiguous = "어느 곳인지 모르겠지만 분위기가 조용하고 따뜻해요";
        var cases = List.of(
                new Harness(address + "\n대구 중구 달구벌대로 2109-17", null, address, null, null, null),
                new Harness(address + "\n📍대구 중구 달구벌대로 2109-17.", null, address, null, null, null),
                new Harness(address + "\n대구 중구 달구벌대로2109-17", null, address, null, null, null),
                new Harness("호텔은 두 곳\n" + address, null, address, null, null, null),
                new Harness("캠핑장 두 곳\n" + address, null, address, null, null, null),
                new Harness("캠핑장 두\n곳\n" + address, null, address, null, null, null),
                new Harness("전시 두 곳\n" + address, null, address, null, null, null),
                new Harness("각 한 번씩 두 곳 방문\n" + address, null, address, null, null, null),
                new Harness(address + "\n대구 중구 동문동 산 20-7", null, address, null, null, null),
                new Harness(address + "\n대구 중구 동문동 20번지", null, address, null, null, null),
                new Harness(address + "\n대구 중구 달구벌대로 지하 2109", null, address, null, null, null),
                new Harness(address + "\n대구 중구 달구벌대로\n2109-17", null, address, null, null, null),
                new Harness(address + "\n대구 중구 달구벌대로 ２１０９－１７", null, address, null, null, null),
                new Harness(address + " 205호", null, address, null, null, null),
                new Harness(address + "\n3층", null, address, null, null, null),
                new Harness(address + "\n" + ambiguous, null, address, null, null, null, List.of(),
                        Map.of("status", "AMBIGUOUS_ATTRIBUTION", "ambiguousEvidenceQuotes", List.of(ambiguous))));
        for (var harness : cases) {
            stubAddressLodging(harness, address);
            var prepared = harness.service.prepareNaver(OWNER,EPOCH,command());
            var projection = prepared.projection();
            assertThat(projection.places().getFirst().lookup().candidates()).hasSize(1);
            assertThat(projection.recovery().nextAction()).isEqualTo("SELECT");
            var encoded = new NaverDurableSourceService(harness.access, () -> null, CLOCK).encode(EPOCH,prepared);
            assertThat(encoded.autoSaveDecision()).isNotEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
        }
    }

    @Test void amenityCountAndWalkingTimeDoNotMakeACompleteAddressAmbiguous() {
        String address = "대구 중구 경상감영길 190";
        var harness = new Harness("주차장 두 곳 안내\n" + address + "\n여기로 10분 정도 걸었어요.", null, address, null, null, null);
        stubAddressLodging(harness, address);
        var prepared = harness.service.prepareNaver(OWNER,EPOCH,command());
        var encoded = new NaverDurableSourceService(harness.access, () -> null, CLOCK).encode(EPOCH,prepared);
        assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
    }

    @Test void parenthesizedFloorWithDifferentLocalFloorPreservesSelection() {
        String building = "대구 중구 경상감영길 190";
        String address = building + " (2층)";
        var harness = new Harness(address, null, address, null, null, null);
        stubAddressLodging(harness, address, building + " 3층");
        var prepared = harness.service.prepareNaver(OWNER,EPOCH,command());
        assertThat(prepared.projection().places().getFirst().lookup().candidates()).hasSize(1);
        var encoded = new NaverDurableSourceService(harness.access, () -> null, CLOCK).encode(EPOCH,prepared);
        assertThat(encoded.autoSaveDecision()).isNotEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
    }

    private static void stubAddressLodging(Harness harness, String address) {
        stubAddressLodging(harness, address, address);
    }

    private static void stubAddressLodging(Harness harness, String address, String localAddress) {
        var discovered = new PlaceDiscovery.Place("찾은 장소",address,null,null,null,null,null,null);
        var local = new PlaceDiscovery.Place("찾은 장소",localAddress,null,"숙박>관광호텔",null,null,null,null);
        when(harness.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),eq(address),eq(address),anyLong(),any()))
                .thenReturn(new PlaceDiscovery.Delivered(List.of(discovered),List.of(),1,0,null,1));
        when(harness.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("찾은 장소 대구 중구"),isNull(),anyLong(),any()))
                .thenReturn(new PlaceDiscovery.Delivered(List.of(local),List.of(),1,0,null,1));
    }

    @Test void addressWithOnlyNonFoodLocalResultsKeepsCompatibleEmptyCountsAndNoSaveObservation() {
        String address="대구 중구 경상감영길 190 2층";
        var h=new Harness(address,null,address,null,null,null);
        var office=new PlaceDiscovery.Place("공유 사무실",address,null,"서비스>사무실",null,null,null,null);
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),eq(address),eq(address),anyLong(),any())).thenReturn(new PlaceDiscovery.Delivered(List.of(office),List.of(),1,0,null));
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any())).thenReturn(new PlaceDiscovery.Delivered(List.of(office),List.of(),1,0,null));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());var response=prepared.projection();
        var lookup=response.places().getFirst().lookup();assertThat(lookup.status()).isEqualTo(NaverPlaceLookup.Status.NO_CANDIDATE);assertThat(lookup.reasonCode()).isEqualTo(NaverPlaceLookup.Reason.NO_REGION_MATCH);
        assertThat(lookup.observedCount()).isOne();assertThat(lookup.rejectedCount()).isOne();assertThat(lookup.rejectionReasonCounts().regionMismatch()).isOne();
        assertThat(lookup.rejectionReasonCounts().regionAddressConflict()).isZero();assertThat(lookup.rejectionReasonCounts().malformedDocument()).isZero();
        assertThat(prepared.observations()).isEmpty();assertThat(response.lookupDiagnostic()).isNull();verifyNoInteractions(h.identities);
    }
    @Test void partialAddressContextDoesNotTurnFailedSerpFetchIntoNoCandidate() {
        String address="대구 중구 경상감영길 190 2층";
        // The unsupported hint is dropped by the real mapper, leaving a usable partial address entry.
        var h=new Harness(address,null,address,null,null,"카페");
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),eq(address),eq(address),anyLong(),any()))
            .thenReturn(new PlaceDiscovery.Failed(new Diagnostic(Diagnostic.Stage.NAVER_SERP_DISCOVERY,Diagnostic.Code.SERP_EXTRACT_FAILED,true)));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());
        var response=prepared.projection();
        assertThat(response.contextStatus()).isEqualTo("PARTIAL");
        assertThat(response.status()).isEqualTo("FAILED");assertThat(response.retryable()).isTrue();
        assertThat(response.lookupDiagnostic().code()).isEqualTo(PlaceProviderDiagnostic.Code.SERP_EXTRACT_FAILED);
        var encoded=new NaverDurableSourceService(h.access,()->null,CLOCK).encode(EPOCH,prepared);
        assertThat(encoded.outcome()).isEqualTo("PLACE_PROVIDER_UNAVAILABLE");assertThat(encoded.retryable()).isTrue();
        assertThat(encoded.failureDiagnostic()).isEqualTo(response.lookupDiagnostic());
        verify(h.dispatcher,times(1)).dispatch(any(),any(),anyString(),nullable(String.class),anyLong(),any());
        verifyNoInteractions(h.identities);
    }
    @Test void actualAuthenticationFailureKeepsNonRetryableCausalDiagnosticAcrossSourceAndDurableLayers() {
        var harness=new Harness("#헤이트커피", "헤이트커피",null,null,null,null);
        when(harness.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("헤이트커피"),nullable(String.class),anyLong(),any())).thenReturn(new PlaceDiscovery.Failed(new Diagnostic(Diagnostic.Stage.NAVER_LOCAL,Diagnostic.Code.AUTHENTICATION_FAILED,false)));
        var prepared=harness.service.prepareNaver(OWNER,EPOCH,command());var r=prepared.projection();
        assertThat(r.status()).isEqualTo("FAILED");assertThat(r.retryable()).isFalse();assertThat(r.lookupDiagnostic().code()).isEqualTo(PlaceProviderDiagnostic.Code.AUTHENTICATION_FAILED);
        var encoded=new NaverDurableSourceService(harness.access,()->null,CLOCK).encode(EPOCH,prepared);assertThat(encoded.outcome()).isEqualTo("PLACE_PROVIDER_UNAVAILABLE");assertThat(encoded.retryable()).isFalse();assertThat(encoded.failureDiagnostic()).isEqualTo(r.lookupDiagnostic());
        verifyNoInteractions(harness.identities);
    }
    @Test void requestDeadlineRetainsAcceptedRowsWithoutInventingACausalProviderDiagnostic() {
        for(boolean blockingFirst:List.of(false,true)) {
            var harness=new Harness("#헤이트커피", "헤이트커피",null,null,null,null);
            if(blockingFirst)when(harness.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("헤이트커피"),nullable(String.class),anyLong(),any())).thenAnswer(call->{
                harness.cancelled.set(true);
                return new PlaceDiscovery.Failed(new Diagnostic(Diagnostic.Stage.NAVER_LOCAL,Diagnostic.Code.AUTHENTICATION_FAILED,false));
            });
            else harness.cancelled.set(true);
            var prepared=harness.service.prepareNaver(OWNER,EPOCH,command());
            var response=prepared.projection();
            assertThat(response.status()).isEqualTo("TIMED_OUT");assertThat(response.reasonCode()).isEqualTo("REQUEST_DEADLINE_EXCEEDED");
            assertThat(response.places().getFirst().lookup().status()).isEqualTo(blockingFirst?NaverPlaceLookup.Status.FAILED:NaverPlaceLookup.Status.NOT_STARTED);
            var durable=new NaverDurableSourceService(harness.access,()->null,CLOCK);var encoded=durable.encode(EPOCH,prepared);
            assertThat(encoded.outcome()).isEqualTo("PROCESSING_DEADLINE_EXCEEDED");assertThat(encoded.retryable()).isTrue();assertThat(encoded.failureDiagnostic()).isNull();
            assertThat(encoded.payload()).isNotEmpty();assertThat(encoded.candidateCount()).isZero();
            var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);assertThat(opened.selection().places()).hasSize(1);
            assertThat(opened.selection().places().getFirst().lookup().diagnostic()).isEqualTo(response.places().getFirst().lookup().diagnostic());
            assertThat(opened.selection().lookupDiagnostic()).isEqualTo(response.lookupDiagnostic());
            var projected=durable.project(OWNER,UUID.randomUUID(),1,"a".repeat(64),NOW.plusSeconds(600),EPOCH,encoded.payload(),Long.MAX_VALUE);
            assertThat(projected.saveProof()).isNull();assertThat(projected.saveProofExpiresAt()).isNull();
            if(!blockingFirst)verifyNoInteractions(harness.dispatcher);
            verifyNoInteractions(harness.identities);
        }
    }
    @Test void partialNamedAndAddressProfilesFailBeforeAnyDiscoveryDispatch(){
        for(boolean named:List.of(true,false)){
            var h=new Harness("헤이트커피 대구 중구 교동 1 카페",named?"헤이트커피":null,"대구 중구 교동 1",null,null,named?null:"카페");
            actualRights(h,Map.of(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name"),NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY,List.of("name")));
            assertThatThrownBy(()->h.service.prepareNaver(OWNER,EPOCH,command())).isInstanceOfSatisfying(NeutralPlaceAccessUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE));
            verifyNoInteractions(h.dispatcher);verifyNoInteractions(h.identities);
        }
    }
    @Test void addressCandidateSurvivesOptionalGeocodeDenialAndDurableRoundTrip(){
        var h=new Harness("대구 중구 공평동 82-8 카페",null,"대구 중구 공평동 82-8",null,null,"카페");
        var fields=com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.PROJECTION_FIELDS.stream().filter(field->!field.equals("websiteUrl")).sorted().toList();
        actualRights(h,Map.of(NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY,fields,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.PROJECTION_FIELDS.stream().sorted().toList(),NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE,List.of("coordinate")));
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("카페든 대구 중구"),nullable(String.class),anyLong(),any())).thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("카페든",null,"대구 중구 공평동 82-8","카페",null,null,null,null)),List.of(),1,0,null));
        when(h.dispatcher.configured(PlaceDiscovery.Kind.ADDRESS_LOCATION)).thenReturn(true);
        when(h.dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("카페든",null,"대구 중구 공평동 82-8","카페",null,null,"https://m.place.naver.com/restaurant/123","123")),List.of(),1,0,null));
        var prepared=h.service.prepareNaver(OWNER,EPOCH,command());assertThat(prepared.observations()).hasSize(1);assertThat(prepared.observations().getFirst().observation().content().coordinate()).isNull();
        verify(h.dispatcher,never()).dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_LOCATION),any(),any(),anyLong(),any());
        var durable=new NaverDurableSourceService(h.access,()->null,CLOCK);var encoded=durable.encode(EPOCH,prepared);var opened=durable.open(OWNER,EPOCH,encoded.payload(),Long.MAX_VALUE);
        assertThat(opened.observations().getFirst().observation().content().name()).isEqualTo("카페든");assertThat(opened.observations().getFirst().rightsBindings()).extracting(NeutralPlaceAccessUseCase.Binding::source).containsExactly(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY);
    }
    static void actualRights(Harness h,Map<NeutralPlaceAccessUseCase.Source,List<String>> fields){
        var configs=new EnumMap<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration>(NeutralPlaceAccessUseCase.Source.class);
        fields.forEach((source,allowed)->{
            var p=new com.pinpop.placeidentity.application.port.in.PlaceRightsProfile(com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.valueOf(source.name()),"test","account","app","fixture","a".repeat(64),EnumSet.allOf(com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Capability.class),allowed,NOW.minusSeconds(1),NOW.plusSeconds(3600),NOW.plusSeconds(3600),"purge",false,false);
            configs.put(source,new NeutralPlaceAccessService.Configuration(p,"account","app"));
        });
        var access=new NeutralPlaceAccessService(owner->new com.pinpop.placeresolution.application.port.out.neutral.NeutralPlaceAuthorityStore.Snapshot(EPOCH,1,true,false),()->configs,()->true,CLOCK);
        when(h.access.bind(eq(OWNER),eq(EPOCH),any(),anyList())).thenAnswer(i->access.bind(OWNER,EPOCH,i.getArgument(2),i.getArgument(3)));
        when(h.access.require(eq(OWNER),eq(EPOCH),anyList(),anyBoolean())).thenAnswer(i->access.require(OWNER,EPOCH,i.getArgument(2),i.getArgument(3)));
    }
    static ResolvePlaceCandidatesCommand command(){return new ResolvePlaceCandidatesCommand("naver-source-test",URL,()->false,Duration.ofSeconds(120));}
    static PlaceDiscovery.Delivered place(){return new PlaceDiscovery.Delivered(List.of(new PlaceDiscovery.Place("헤이트커피",null,"대구 중구 교동 1","카페,디저트>카페",new PlaceDiscovery.Coordinate(new BigDecimal("128.6"),new BigDecimal("35.87"),PlaceDiscovery.CoordinateKind.NAVER_POI),null,null,null)),List.of(),1,0,null);}
    static final class Harness {
        PlaceCandidateResolutionResponseV3.ContextOrigin origin=PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST;
        final java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        final PlaceCandidateResolutionService pipeline=mock(PlaceCandidateResolutionService.class);final NaverDiscoveryDispatcher dispatcher=mock(NaverDiscoveryDispatcher.class);
        final NeutralPlaceAccessUseCase access=mock(NeutralPlaceAccessUseCase.class);final NaverCandidateAuthorityUseCase identities=mock(NaverCandidateAuthorityUseCase.class);final NaverSourceResolutionService service;
        Harness(String caption,String name,String address,String entryRegion,String collectionRegion,String hint) {
            this(caption,name,address,entryRegion,collectionRegion,hint,List.of());
        }
        Harness(String caption,String name,String address,String entryRegion,String collectionRegion,String hint,List<Map<String,Object>> tags) {
            this(caption, name, address, entryRegion, collectionRegion, hint, tags,
                    Map.of("status", "NOT_STATED_FOR_PLACE", "ambiguousEvidenceQuotes", List.of()));
        }
        Harness(String caption,String name,String address,String entryRegion,String collectionRegion,String hint,
                List<Map<String,Object>> tags,Map<String,Object> attribution) {
            this(caption,name,address,entryRegion,collectionRegion,hint,tags,attribution,null);
        }
        Harness(String caption,String name,String address,String entryRegion,String collectionRegion,String hint,
                List<Map<String,Object>> tags,Map<String,Object> attribution,String branch) {
            var mapper=JsonMapper.builder().build();var entry=new LinkedHashMap<String,Object>();entry.put("placeName",field(name));entry.put("branchHint",field(branch));entry.put("regionHint",field(entryRegion));entry.put("addressHint",field(address));entry.put("contextHint",field(hint));entry.put("entryEvidenceQuote",null);
            entry.put("attribution",attribution);
            // JSON null is represented explicitly rather than a fabricated source description.
            var summary=new LinkedHashMap<String,Object>();summary.put("value",null);summary.put("evidenceQuotes",List.of());entry.put("summary",summary);
            for(String key:List.of("keywords","mentionedItems","businessHours"))entry.put(key,List.of());
            var title=new LinkedHashMap<String,Object>();title.put("value",null);title.put("evidenceQuotes",List.of());
            var root=Map.of("collectionContext",Map.of("collectionRegionText",field(collectionRegion),"declaredPlaceCount",field(null)),"sourcePresentation",Map.of("status",tags.isEmpty()?"NOT_STATED":"AVAILABLE","title",title,"tags",tags),"sharedPlaceClaims",List.of(),"places",List.of(entry),"nonCandidateMentions",List.of());
            var extraction=new SourceContextProfileV3().extraction();var mapped=new SourceContextMapperV3().validate(mapper.writeValueAsString(root),caption,extraction);assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
            var record=new SourceContextCacheRecord(UUID.randomUUID(),mapped.snapshot(),mapped.digests());
            var state=new NeutralPlaceAccessUseCase.State(EPOCH,1,true,false);when(access.state(OWNER)).thenReturn(state);when(access.require(eq(OWNER),eq(EPOCH),anyList(),anyBoolean())).thenReturn(state);
            when(access.bind(eq(OWNER),eq(EPOCH),any(),anyList())).thenAnswer(i->new NeutralPlaceAccessUseCase.Binding(i.getArgument(2),"offline-rights","a".repeat(64),((List<String>)i.getArgument(3)).stream().distinct().sorted().toList(),NOW.plusSeconds(3600),NOW.plusSeconds(3600)));
            when(identities.inspect(any(),any(),any(),any(),anyLong())).thenReturn(new NaverCandidateAuthorityUseCase.Decision(NaverPlaceCandidate.IdentitySelection.NEW,null,null,0,List.of(),"b".repeat(64)));
            when(pipeline.resolveSource(any(),any())).thenAnswer(i->{var mode=(PlaceCandidateResolutionService.SourceResolutionMode<?>)i.getArgument(1);var target=((com.pinpop.extraction.application.port.in.InstagramUrlValidation.Valid)com.pinpop.extraction.application.port.in.InstagramUrlValidation.validate(URL)).url();
                var source=new com.pinpop.extraction.application.port.in.CurrentPublicSource(target,com.pinpop.extraction.application.port.in.Caption.fromRawText(caption),com.pinpop.extraction.application.port.in.ResolvedContentType.POST,null,NOW,com.pinpop.extraction.application.port.in.CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V1);
                return mode.currentWinner(new ResolvePlaceCandidatesCommand("naver-source-test",URL,cancelled::get,Duration.ofSeconds(120)),Long.MAX_VALUE,source,acquired(caption),caption,record,origin,mock(AdmissionLease.class));});
            service=new NaverSourceResolutionService(pipeline,mock(SourceContextExtraction.class),extraction,text->null,()->true,()->true,mock(ProviderConcurrencyCoordinator.class),new NaverEntryDiscoveryService(dispatcher),access,identities,CLOCK);
        }
    }
    /** Starts at the common validated cache-winner callback, using the caller's real candidate authority. */
    public static PrepareNaverPlaceCandidatesUseCase.Prepared prepareCaptionSnapshot(UUID owner, UUID epoch, String url,
            String caption, SourceContextCacheRecord record, PlaceCandidateResolutionResponseV3.ContextOrigin origin,
            NeutralPlaceAccessUseCase access,
            NaverCandidateAuthorityUseCase identities, NaverDiscoveryDispatcher dispatcher, Clock clock) {
        var pipeline=mock(PlaceCandidateResolutionService.class);
        var extraction=new SourceContextProfileV3().extraction();
        var command=new ResolvePlaceCandidatesCommand("naver-source-cache-fixture",url,()->false,Duration.ofSeconds(120));
        when(pipeline.resolveSource(any(),any())).thenAnswer(i -> {
            var mode=(PlaceCandidateResolutionService.SourceResolutionMode<?>)i.getArgument(1);
            var target=((com.pinpop.extraction.application.port.in.InstagramUrlValidation.Valid)
                    com.pinpop.extraction.application.port.in.InstagramUrlValidation.validate(url)).url();
            var source=new com.pinpop.extraction.application.port.in.CurrentPublicSource(target,
                    com.pinpop.extraction.application.port.in.Caption.fromRawText(caption),
                    com.pinpop.extraction.application.port.in.ResolvedContentType.POST,null,clock.instant(),
                    com.pinpop.extraction.application.port.in.CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V1);
            return mode.currentWinner(command,System.nanoTime()+Duration.ofSeconds(20).toNanos(),source,null,caption,record,
                    origin,mock(AdmissionLease.class));
        });
        var service=new NaverSourceResolutionService(pipeline,mock(SourceContextExtraction.class),extraction,text->null,
                ()->true,()->true,mock(ProviderConcurrencyCoordinator.class),new NaverEntryDiscoveryService(dispatcher),
                access,identities,clock);
        return service.prepareNaver(owner,epoch,command);
    }
    static Map<String,Object> field(Object value){var f=new LinkedHashMap<String,Object>();f.put("value",value);f.put("evidenceQuote",value);return f;}
    static PlaceResolutionProjectionMapper.Acquired acquired(String caption) {
        var omitted=new PlaceCandidateResolutionResponse.CoverageChannel(PlaceCandidateResolutionResponse.CaptionStatus.OMITTED,PlaceCandidateResolutionResponse.ChannelOmittedReason.NOT_REQUESTED_BY_SCOPE);
        var collected=new PlaceCandidateResolutionResponse.CoverageChannel(PlaceCandidateResolutionResponse.CaptionStatus.COLLECTED,null);
        var document=new PlaceCandidateResolutionResponse.SourceDocument(URL,"NaverSource1",PlaceCandidateResolutionResponse.ResolvedContentType.POST,new PlaceCandidateResolutionResponse.Caption(caption,PlaceCandidateResolutionResponse.CaptionStatus.COLLECTED,null,caption.getBytes(java.nio.charset.StandardCharsets.UTF_8).length),
                new PlaceCandidateResolutionResponse.Coverage(PlaceCandidateResolutionResponse.CoverageOverall.PARTIAL,new PlaceCandidateResolutionResponse.CoverageChannels(collected,omitted,omitted)),new PlaceCandidateResolutionResponse.Provenance("APIFY_ACTOR","apify/instagram-scraper","3.1.24","3.1.24",PlaceResolutionContract.SOURCE_PREVIEW_PROFILE_VERSION,"2026-10-15T00:00:00.000Z"),null);
        return new PlaceResolutionProjectionMapper.Acquired(new PlaceCandidateResolutionResponse.Input("INSTAGRAM",URL,PlaceCandidateResolutionResponse.InputRouteKind.POST),new PlaceCandidateResolutionResponse.Access(PlaceCandidateResolutionResponse.AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,PlaceResolutionContract.ACCESS_POLICY_VERSION),document,
                new PlaceCandidateResolutionResponse.StageOutcome<>(PlaceCandidateResolutionResponse.AcquisitionStatus.SUCCEEDED,null,false,List.of()),new PlaceCandidateResolutionResponse.StageOutcome<>(PlaceCandidateResolutionResponse.CleanupStatus.SUCCEEDED,null,false,List.of()));
    }
}
