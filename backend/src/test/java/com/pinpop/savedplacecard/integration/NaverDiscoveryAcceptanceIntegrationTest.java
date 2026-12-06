package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.domain.SourceInformationChoice;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.charset.StandardCharsets;

/** Actual coordinator, loopback transports and V27 persistence at the ten-selection boundary. */
class NaverDiscoveryAcceptanceIntegrationTest {
    @org.junit.jupiter.api.BeforeAll static void start()throws Exception { NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(32); }
    @org.junit.jupiter.api.AfterAll static void stop() { NaverMapSaveIntegrationTest.database.close(); }
    static long deadline(){return NaverMapSaveIntegrationTest.deadline();}
    @org.junit.jupiter.api.Test void tenAutomaticSelectionsCompareSaveAndReplayWithOriginalSnapshots()throws Exception { batchTen(false); }
    @org.junit.jupiter.api.Test void tenMixedAutomaticAndActualManualSelectionsCompareSaveAndReplay()throws Exception { batchTen(true); }
    @org.junit.jupiter.api.Test void rawMapAddressUsesOnlyGeocodeAndCannotIssueAPlaceProof()throws Exception { addressFocus(true); }
    @org.junit.jupiter.api.Test void normalEmptyMapLocalAddsOneGeocodeAndCannotIssueAPlaceProof()throws Exception { addressFocus(false); }
    @org.junit.jupiter.api.Test void normalEmptyManualLocalDoesNotFallBackToGeocodeOrTavily()throws Exception { manualEmptyHasNoGeocode(); }
    @org.junit.jupiter.api.Test void partialLocalRightsRejectMapAndManualBeforeReservationOrDispatch()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            restrict(f,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name"));var unexpected=unexpectedProviders(f);
            denied(()->f.searches.search(new NaverMapPlaceSearchUseCase.Command(f.owner,"샘플카페",deadline(),()->false)));
            denied(()->f.searches.search(new NaverManualPlaceSearchUseCase.Command(f.owner,"https://www.instagram.com/p/Probe/","샘플카페",false,deadline(),()->false)));
            assertThat(f.dispatches).hasValue(0);assertThat(unexpected).hasValue(0);assertThat(NaverMapSaveIntegrationTest.database.count("paid_extraction_budget_windows")).isZero();
        }
    }
    @org.junit.jupiter.api.Test void coordinateOnlyRightsRejectBothAddressFocusRoutesBeforeDispatch()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            restrict(f,NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE,List.of("coordinate"));var unexpected=unexpectedProviders(f);
            denied(()->f.searches.search(new NaverMapPlaceSearchUseCase.Command(f.owner,"서울 중구 세종대로 1",deadline(),()->false)));
            denied(()->f.searches.search(new NaverManualPlaceSearchUseCase.Command(f.owner,"https://www.instagram.com/p/Probe/","서울 중구 세종대로 1",true,deadline(),()->false)));
            assertThat(f.dispatches).hasValue(0);assertThat(unexpected).hasValue(0);assertThat(NaverMapSaveIntegrationTest.database.count("paid_extraction_budget_windows")).isZero();
        }
    }
    @org.junit.jupiter.api.Test void optionalGeocodeIsAuthorizedOnlyWhenAnEmptyMapSearchNeedsIt()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            restrict(f,NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE,List.of("coordinate"));
            var fields=com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.PROJECTION_FIELDS.stream().filter(field->!List.of("externalAlias","observedPlaceUrl").contains(field)).sorted().toList();
            restrict(f,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,fields);var unexpected=unexpectedProviders(f);
            assertThat(f.search().results()).hasSize(1);
            f.server.removeContext("/search/v1/local");f.server.createContext("/search/v1/local",e->{f.dispatches.incrementAndGet();byte[] body="{\"items\":[]}".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();});
            var manual=(NaverMapPlaceSearchUseCase.Response)f.searches.search(new NaverManualPlaceSearchUseCase.Command(f.owner,"https://www.instagram.com/p/Probe/","검색결과없는상호",false,deadline(),()->false));assertThat(manual.results()).isEmpty();
            denied(()->f.searches.search(new NaverMapPlaceSearchUseCase.Command(f.owner,"검색결과없는상호",deadline(),()->false)));
            assertThat(f.dispatches).hasValue(3);assertThat(unexpected).hasValue(0);
        }
    }
    @org.junit.jupiter.api.Test void tenAddressEntriesTraverseActualSerpThenThirtyLocalCallsAndRetainFiveOfFifteenEach()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var json=tools.jackson.databind.json.JsonMapper.builder().build();var address=new java.util.concurrent.atomic.AtomicReference<String>();var serp=new AtomicInteger();var geocode=new AtomicInteger();
            f.server.createContext("/extract",e->{serp.incrementAndGet();var body=json.readTree(e.getRequestBody().readAllBytes());String url=body.path("urls").get(0).asString();String a=address.get();String enc=java.net.URLEncoder.encode(a,StandardCharsets.UTF_8).replace("+","%20");
                String markdown=a+"\n\n[길찾기](https://map.naver.com/p/directions/-/1,2,"+enc+",1,PLACE_POI/-/car)\n\n*이 주소의 장소*\n\n";
                for(int n=0;n<3;n++)markdown+="* [샘플"+n+"카페](https://map.naver.com/p/entry/place/"+(100+n)+"?lng=128.6&lat=35.8)\n\n  [길찾기](https://map.naver.com/p/directions/-/14315628,4282710,샘플"+n+","+(100+n)+",PLACE_POI/-/car)\n\n";
                byte[] out=json.writeValueAsBytes(Map.of("results",List.of(Map.of("url",url,"raw_content",markdown)),"failed_results",List.of(),"usage",Map.of("credits",1)));e.sendResponseHeaders(200,out.length);e.getResponseBody().write(out);e.close();});
            f.server.removeContext("/search/v1/local");f.server.createContext("/search/v1/local",e->{f.dispatches.incrementAndGet();String query=java.net.URLDecoder.decode(e.getRequestURI().getRawQuery(),StandardCharsets.UTF_8);String name=query.substring(query.indexOf("query=")+6).split("[ &]")[0];var items=new ArrayList<Map<String,String>>();for(int n=1;n<=5;n++)items.add(Map.of("title",name,"category","카페","address",address.get()+" "+n+"층","mapx","1286000000","mapy","358000000"));byte[] out=json.writeValueAsBytes(Map.of("items",items));e.sendResponseHeaders(200,out.length);e.getResponseBody().write(out);e.close();});
            f.server.createContext("/map-geocode/v2/geocode",e->{geocode.incrementAndGet();e.sendResponseHeaders(500,-1);e.close();});
            String origin="http://127.0.0.1:"+f.server.getAddress().getPort();
            var adapter=new com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter(f.transport,new com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter.Endpoints(java.net.URI.create(origin+"/search/v1/local"),java.net.URI.create(origin+"/map-geocode/v2/geocode"),java.net.URI.create(origin+"/extract")),new com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter.Credentials("test","test",null,null,"test"),Map.of());
            var dispatcher=new com.pinpop.placeresolution.application.service.NaverDiscoveryDispatcher(adapter,f.coordinator);var discovery=new com.pinpop.placeresolution.application.service.NaverEntryDiscoveryService(dispatcher);
            var policy=new com.pinpop.paidadmission.domain.PaidAdmissionPolicy(true,10,1,10000,100,100,100,100,100,100);
            var budget=new com.pinpop.paidadmission.infrastructure.persistence.TransactionalPaidProviderBudget(new com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget(NaverMapSaveIntegrationTest.database.jdbc,policy),NaverMapSaveIntegrationTest.database.tx);
            var paid=new com.pinpop.paidadmission.application.service.SyncExtractionAdmissionService(policy,new com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService(budget));
            long deadline=System.nanoTime()+120_000_000_000L;
            try(var reservation=paid.admit(f.owner,com.pinpop.paidadmission.application.port.in.PaidExtractionOperation.NAVER_SOURCE,()->false);
                var request=((com.pinpop.providerconcurrency.application.port.in.AdmissionResult.Granted)f.coordinator.acquireRequest(new com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand(com.pinpop.providerconcurrency.application.port.in.ProviderRoute.PLACE_RESOLUTION,deadline,()->false))).lease()) {
                var stage=new com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand(request,com.pinpop.providerconcurrency.application.port.in.ProviderStage.APIFY,deadline,()->false);
                try(var apify=((com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult.Granted)f.coordinator.acquireStage(stage)).lease()){apify.recordDispatch(1);f.coordinator.recordCleanupTerminal(request,"SUCCEEDED","NONE");}
                f.coordinator.recordStageBypass(new com.pinpop.providerconcurrency.application.port.in.StageBypassCommand(request,com.pinpop.providerconcurrency.application.port.in.ProviderStage.GEMINI,com.pinpop.providerconcurrency.application.port.in.StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE));
                f.coordinator.activateNaverDiscovery(request,com.pinpop.providerconcurrency.application.port.in.NaverDiscoveryMode.SOURCE);
                for(int entry=0;entry<10;entry++) {
                    address.set("대구 중구 공평동 "+(82+entry)+"-8");var found=discovery.discover(request,null,address.get(),null,"카페",deadline,()->false);
                    assertThat(found.outcome()).as(found.toString()).isEqualTo(com.pinpop.placeresolution.application.service.NaverEntryDiscoveryService.Outcome.CANDIDATES);assertThat(found.candidates()).hasSize(5);assertThat(found.observed()).isEqualTo(15);assertThat(found.counts().candidateLimit()).isEqualTo(10);assertThat(found.counts().total()).isEqualTo(10);assertThat(found.limitReached()).isTrue();assertThat(found.diagnostic()).isNull();
                    assertThat(found.candidates()).allSatisfy(c->{assertThat(c.place().coordinate().kind()).isEqualTo(com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.CoordinateKind.NAVER_POI);assertThat(c.place().observedPlaceUrl()).isNull();assertThat(c.serpMapLink()).isFalse();});
                }
                assertThatThrownBy(()->dispatcher.dispatch(request,com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Kind.NAMED_SEARCH,"추가",null,deadline,()->false)).isInstanceOf(RuntimeException.class);
            }
            assertThat(f.dispatches).hasValue(30);assertThat(serp).hasValue(10);assertThat(geocode).hasValue(0);
            assertThat(NaverMapSaveIntegrationTest.database.admin.sql("select apify_used||':'||gemini_used||':'||kakao_used||':'||naver_local_used||':'||naver_geocode_used||':'||tavily_basic_credit_used from pinpop.paid_extraction_budget_windows").query(String.class).single()).isEqualTo("1:2:0:30:0:10");
            assertThat(NaverMapSaveIntegrationTest.database.count("user_place_cards")).isZero();
        }
    }
    static void restrict(NaverMapSaveIntegrationTest.Flow f,NeutralPlaceAccessUseCase.Source source,List<String> fields){
        var config=f.profiles.get().get(source);var p=config.profile();
        var profile=new com.pinpop.placeidentity.application.port.in.PlaceRightsProfile(p.source(),p.id(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.capabilities(),fields.stream().sorted().toList(),p.validFrom(),p.validUntil(),p.retentionDeadline(),p.deletionObligation(),false,false);
        var profiles=new EnumMap<NeutralPlaceAccessUseCase.Source,com.pinpop.placeresolution.application.service.NeutralPlaceAccessService.Configuration>(NeutralPlaceAccessUseCase.Source.class);profiles.putAll(f.profiles.get());profiles.put(source,new com.pinpop.placeresolution.application.service.NeutralPlaceAccessService.Configuration(profile,config.account(),config.app()));f.profiles.set(Map.copyOf(profiles));
    }
    static AtomicInteger unexpectedProviders(NaverMapSaveIntegrationTest.Flow f){var calls=new AtomicInteger();for(String path:List.of("/map-geocode/v2/geocode","/extract"))f.server.createContext(path,e->{calls.incrementAndGet();e.sendResponseHeaders(500,-1);e.close();});return calls;}
    static void denied(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation){assertThatThrownBy(operation).isInstanceOfSatisfying(NeutralPlaceAccessUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE));}
    static void batchTen(boolean mixed)throws Exception {
        try(var f=new NaverSourceBatchIntegrationTest.Fixture(10,false,"SAME")) {
            var proof=f.proof;
            if(mixed) {
                var verified=f.flow.proofs.verify(f.flow.owner,f.proof.saveProof(),f.ids,deadline());
                var observations=verified.selections().stream().map(NaverSelectionProofUseCase.Selected::observation).toList();
                var inventory=f.flow.proofs.issue(new NaverSelectionProofUseCase.Inventory(f.flow.owner,verified.dataEpoch(),verified.context(),NaverSelectionProofUseCase.Origin.AUTO,f.url,verified.sourceBinding(),observations.subList(0,5),verified.expiresAt()),deadline());
                var inputs=new ArrayList<NaverSelectionProofUseCase.Input>();
                for(var o:observations.subList(0,5))inputs.add(new NaverSelectionProofUseCase.Input(o.candidateId(),o.sourceEntryId(),"AUTO",null,null));
                var manuals=new ArrayList<String>();
                for(int i=6;i<=10;i++) {
                    var response=(NaverMapPlaceSearchUseCase.Response)f.flow.searches.search(new NaverManualPlaceSearchUseCase.Command(f.flow.owner,f.url,"샘플카페 서울 중구",false,deadline(),()->false));
                    assertThat(response.results()).hasSize(1);var candidate=(NaverPlaceCandidate)response.results().getFirst();
                    manuals.add(response.selectionProof());inputs.add(new NaverSelectionProofUseCase.Input(candidate.candidateId(),"pc-"+i,"MANUAL",new NaverSelectionProofUseCase.SourceContext(f.job,1,"pc-"+i),null));
                }
                proof=f.flow.proofs.compose(new NaverSelectionProofUseCase.Command(f.flow.owner,verified.context(),f.url,null,inventory.saveProof(),manuals,inputs,deadline()));
            }
            var db=NaverMapSaveIntegrationTest.database;int calls=f.flow.dispatches.get();
            assertThat(calls).isEqualTo(mixed?6:1);
            var ids=proof.selectedCandidateIds();assertThat(ids).hasSize(10).doesNotHaveDuplicates();
            var comparison=f.service.compare(new SaveNaverPlaceBatchUseCase.Comparison(f.flow.owner,f.url,proof.saveProof(),ids,List.of(),deadline()));
            assertThat(comparison.items()).hasSize(10);assertThat(comparison.items()).extracting(SaveNaverPlaceBatchUseCase.Item::action).containsOnly("NEW");
            assertThat(db.count("place_identities")).isZero();assertThat(db.count("user_place_cards")).isZero();
            var selections=ids.stream().map(id->new SaveNaverPlaceBatchUseCase.Selection(id,null,new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO))).toList();
            String key=UUID.randomUUID().toString();var command=new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,proof.saveProof(),key,selections,deadline());
            var saved=f.service.save(command);assertThat(saved.items()).hasSize(10);
            assertThat(saved.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::selectionIndex).containsExactly(0,1,2,3,4,5,6,7,8,9);
            assertThat(saved.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::revision).containsExactly(1L,2L,3L,4L,5L,6L,7L,8L,9L,10L);
            var card=saved.items().getFirst().cardId();assertThat(saved.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::cardId).containsOnly(card);
            assertThat(db.count("place_identities")).isOne();assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("place_selection_bindings")).isEqualTo(10);assertThat(db.count("place_observations")).isEqualTo(10);assertThat(db.count("user_place_card_sources")).isOne();
            assertThat(db.admin.sql("select count(*) from pinpop.user_place_card_sources where source_context_snapshot_id is not null and source_place_context_id='pc-1'").query(Long.class).single()).isOne();
            assertThat(f.flow.reader.detail(f.flow.owner,card,deadline()).orElseThrow().sourceInformation().summary()).contains("라떼가 맛있는 공간");
            var replay=f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,proof.saveProof(),key,selections,deadline()));assertThat(replay).isEqualTo(saved);
            var newKey=f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,proof.saveProof(),UUID.randomUUID().toString(),selections,deadline()));assertThat(newKey.items()).hasSize(10);assertThat(newKey.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::cardId).containsOnly(card);
            assertThat(db.count("place_identities")).isOne();assertThat(db.count("place_observations")).isEqualTo(10);assertThat(db.count("place_selection_bindings")).isEqualTo(10);assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(2);
            assertThat(db.count("provider_places")).isZero();assertThat(db.count("place_enrichment_jobs")).isZero();assertThat(f.flow.dispatches).hasValue(calls);
        }
    }
    @org.junit.jupiter.api.Test void explicitManualAddressFocusUsesTheAddressModeRoute()throws Exception { addressFocus(true,true); }
    static void addressFocus(boolean raw)throws Exception { addressFocus(raw,false); }
    static void addressFocus(boolean raw,boolean manual)throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow(true,null,true)) {
            var geocode=new AtomicInteger();var extract=new AtomicInteger();var queries=new java.util.concurrent.CopyOnWriteArrayList<String>();
            f.server.createContext("/map-geocode/v2/geocode",e->{geocode.incrementAndGet();queries.add(java.net.URLDecoder.decode(e.getRequestURI().getRawQuery(),StandardCharsets.UTF_8));byte[] body="{\"status\":\"OK\",\"addresses\":[{\"roadAddress\":\"서울 중구 세종대로 1\",\"x\":\"126.9873882\",\"y\":\"37.5666103\"}]}".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();});
            f.server.createContext("/extract",e->{extract.incrementAndGet();e.sendResponseHeaders(500,-1);e.close();});
            if(!raw){f.server.removeContext("/search/v1/local");f.server.createContext("/search/v1/local",e->{f.dispatches.incrementAndGet();byte[] body="{\"items\":[]}".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();});}
            String query=raw?"서울 중구 세종대로 1":"검색결과없는상호";
            var result=manual?f.searches.search(new NaverManualPlaceSearchUseCase.Command(f.owner,"https://www.instagram.com/p/Probe/",query,true,deadline(),()->false)):f.searches.search(new NaverMapPlaceSearchUseCase.Command(f.owner,query,deadline(),()->false));assertThat(result).isInstanceOf(NaverMapPlaceSearchUseCase.Response.class);var response=(NaverMapPlaceSearchUseCase.Response)result;
            assertThat(response.status()).isEqualTo("FOUND");assertThat(response.results()).hasSize(1);assertThat(response.results().getFirst()).isInstanceOf(NaverMapPlaceSearchUseCase.AddressFocus.class);
            var address=(NaverMapPlaceSearchUseCase.AddressFocus)response.results().getFirst();assertThat(address.coordinate().lat()).isEqualByComparingTo("37.5666103");assertThat(address.coordinate().lng()).isEqualByComparingTo("126.9873882");assertThat(address.coordinate().kind()).isEqualTo(NaverPlaceCandidate.CoordinateKind.ADDRESS_GEOCODE);
            assertThat(response.selectionProof()).isNull();assertThat(response.expiresAt()).isNull();assertThat(queries).hasSize(1);assertThat(queries.getFirst()).contains("query="+query);assertThat(geocode).hasValue(1);assertThat(f.dispatches).hasValue(raw?0:1);assertThat(extract).hasValue(0);
            assertThatThrownBy(()->f.proofs.compose(new NaverSelectionProofUseCase.Command(f.owner,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.MAP_SEARCH,response.searchId(),0),null,null,null,List.of(),List.of(new NaverSelectionProofUseCase.Input(address.resultId(),null,null,null,null)),deadline()))).isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
            var db=NaverMapSaveIntegrationTest.database;assertThat(db.count("place_identities")).isZero();assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("place_observations")).isZero();
        }
    }
    static void manualEmptyHasNoGeocode()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var unexpected=new AtomicInteger();f.server.removeContext("/search/v1/local");f.server.createContext("/search/v1/local",e->{f.dispatches.incrementAndGet();byte[] body="{\"items\":[]}".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();});
            f.server.createContext("/map-geocode/v2/geocode",e->{unexpected.incrementAndGet();e.sendResponseHeaders(500,-1);e.close();});f.server.createContext("/extract",e->{unexpected.incrementAndGet();e.sendResponseHeaders(500,-1);e.close();});
            var result=(NaverMapPlaceSearchUseCase.Response)f.searches.search(new NaverManualPlaceSearchUseCase.Command(f.owner,"https://www.instagram.com/p/Probe/","검색결과없는상호",false,deadline(),()->false));
            assertThat(result.status()).isEqualTo("NO_RESULTS");assertThat(result.results()).isEmpty();assertThat(result.selectionProof()).isNull();assertThat(f.dispatches).hasValue(1);assertThat(unexpected).hasValue(0);
        }
    }
}
