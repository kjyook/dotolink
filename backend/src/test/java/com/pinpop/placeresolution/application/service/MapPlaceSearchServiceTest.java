package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.infrastructure.kakao.*;
import com.pinpop.providerconcurrency.application.service.*;
import com.pinpop.paidadmission.application.service.*;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import org.junit.jupiter.api.*;

class MapPlaceSearchServiceTest {
    static final UUID OWNER=UUID.fromString("00000000-0000-4000-8000-000000000811");
    static final Clock CLOCK=Clock.fixed(Instant.parse("2026-10-05T00:00:00Z"),ZoneOffset.UTC);
    static final String EMPTY="{\"meta\":{\"is_end\":true},\"documents\":[]}";
    static final String PLACE="{\"id\":\"811\",\"place_name\":\"합성 카페\",\"category_name\":\"카페\",\"address_name\":\"서울 마포구\",\"road_address_name\":\"\",\"x\":\"127\",\"y\":\"37\",\"place_url\":\"https://place.map.kakao.com/811\"}";
    static String response(String documents){return "{\"meta\":{\"is_end\":true},\"documents\":["+documents+"]}";}
    static String address(String name){return response("{\"x\":\"127\",\"y\":\"37\",\"road_address\":{\"address_name\":\"서울 마포구\",\"building_name\":\""+name+"\"}}");}
    final AtomicReference<String> keyword=new AtomicReference<>(response(PLACE)),address=new AtomicReference<>(address("합성 건물"));
    final AtomicInteger keywordStatus=new AtomicInteger(200),delayMillis=new AtomicInteger();
    final List<URI> requests=new CopyOnWriteArrayList<>();final List<PaidProviderBudget.Vector> vectors=new CopyOnWriteArrayList<>();
    final AtomicInteger overlayCalls=new AtomicInteger();
    HttpServer server;ExecutorService executor;JdkKakaoHttpTransport transport;
    BoundedProviderConcurrencyCoordinator coordinator;KakaoLookupDispatcher dispatcher;MapPlaceSelectionProofService proofs;MapPlaceSearchService service;
    @BeforeEach void start()throws Exception{
        server=HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(),0),0);executor=Executors.newCachedThreadPool();server.setExecutor(executor);
        server.createContext("/v2/local/search/",exchange->{
            requests.add(exchange.getRequestURI());boolean poi=exchange.getRequestURI().getPath().endsWith("keyword.json");
            try{Thread.sleep(delayMillis.get());}catch(InterruptedException stopped){Thread.currentThread().interrupt();}
            byte[] body=(poi?keyword.get():address.get()).getBytes(StandardCharsets.UTF_8);
            try{exchange.sendResponseHeaders(poi?keywordStatus.get():200,body.length);exchange.getResponseBody().write(body);}catch(java.io.IOException cancelled){ }finally{exchange.close();}
        });server.start();
        transport=new JdkKakaoHttpTransport(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build());
        coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});
        dispatcher=new KakaoLookupDispatcher(new KakaoPlaceLookupAdapter(transport,URI.create("http://127.0.0.1:"+server.getAddress().getPort()),"loopback-only-key"),coordinator);
        proofs=new MapPlaceSelectionProofService(PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test"),CLOCK,new SecureRandom());
        var budget=new PaidProviderBudgetReservationService(vector->{vectors.add(vector);return new PaidProviderBudget.Reservation(true,0);});
        var admission=new SyncExtractionAdmissionService(new PaidAdmissionPolicy(true,10,1,100,100,100,100),budget);
        service=new MapPlaceSearchService(()->true,admission,coordinator,dispatcher,proofs,()->(owner,ids)->{overlayCalls.incrementAndGet();return Map.of("811",OWNER);},CLOCK);
    }
    @AfterEach void close(){if(service!=null)service.close();if(dispatcher!=null)dispatcher.close();if(coordinator!=null)coordinator.close();if(transport!=null)transport.close();if(server!=null)server.stop(0);if(executor!=null)executor.shutdownNow();}
    MapPlaceSearchUseCase.Command command(){return new MapPlaceSearchUseCase.Command(OWNER,"합성 장소",System.nanoTime()+8_000_000_000L,()->false);}
    @Test void keywordSearchKeepsProviderOrderAndOwnerOverlayAndReservesTwoUnitsWithoutFallback(){
        keyword.set(response(PLACE+","+PLACE));var response=(MapPlaceSearchUseCase.Response)service.search(command());
        assertThat(response.results()).hasSize(1);var row=(MapPlaceSearchUseCase.Place)response.results().getFirst();assertThat(row.savedCardId()).isEqualTo(OWNER);
        assertThat(requests).hasSize(1);assertThat(requests.getFirst().getRawQuery()).contains("page=1&size=5&sort=accuracy");
        assertThat(vectors).containsExactly(new PaidProviderBudget.Vector(0,0,2));assertThat(overlayCalls).hasValue(1);
        assertThat(proofs.verify(OWNER,response.selectionProof(),row.resultId())).isInstanceOf(VerifyMapPlaceSelectionUseCase.Selection.class);
        assertThat(proofs.verify(UUID.randomUUID(),response.selectionProof(),row.resultId())).isEqualTo(new VerifyMapPlaceSelectionUseCase.Rejected(VerifyMapPlaceSelectionUseCase.Reason.INVALID));
        assertThat(response.expiresAt()).isEqualTo(CLOCK.instant().plusSeconds(600));
    }
    @Test void onlySuccessfulEmptyKeywordFallsBackToThreeFocusOnlyAddressResults(){
        keyword.set(EMPTY);var response=(MapPlaceSearchUseCase.Response)service.search(command());
        assertThat(response.selectionProof()).isNull();assertThat(response.expiresAt()).isNull();assertThat(response.results()).hasSize(1);
        var row=(MapPlaceSearchUseCase.Address)response.results().getFirst();assertThat(row.displayName()).isEqualTo("합성 건물");assertThat(row.resultId()).endsWith(":address:1");
        assertThat(requests).hasSize(2);assertThat(requests.getLast().getRawQuery()).contains("page=1&size=3&analyze_type=similar");
        assertThat(overlayCalls).hasValue(0);assertThat(vectors).containsExactly(new PaidProviderBudget.Vector(0,0,2));
    }
    @Test void emptyAddressReturnsNoResultsWithoutProofOrOverlay(){keyword.set(EMPTY);address.set(EMPTY);
        var result=(MapPlaceSearchUseCase.Response)service.search(command());assertThat(result.status()).isEqualTo("NO_RESULTS");assertThat(result.results()).isEmpty();assertThat(requests).hasSize(2);}
    @Test void malformedAnd429KeywordNeverFallBackOrReturnPartialSuccess(){
        keyword.set("{broken}");assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_PROVIDER_FAILED));assertThat(requests).hasSize(1);
        keywordStatus.set(429);keyword.set(EMPTY);assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_RATE_LIMITED));assertThat(requests).hasSize(2);assertThat(overlayCalls).hasValue(0);
    }
    @Test void oversizedKeywordIsTypedAndNoFallbackOrProofIsIssued(){keyword.set(" ".repeat(131073));
        assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_RESULT_TOO_LARGE));assertThat(requests).hasSize(1);assertThat(overlayCalls).hasValue(0);}
    @Test void malformedAddressRankGapOrBuildingFieldRejectsTheWholeResponse(){keyword.set(EMPTY);
        for(String body:List.of(response("null,{\"x\":\"127\",\"y\":\"37\",\"address\":{\"address_name\":\"서울\"}}"),address("a".repeat(1025)),address("bad\\nname"))){
            address.set(body);assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_PROVIDER_FAILED));
        }assertThat(requests).hasSize(6);assertThat(overlayCalls).hasValue(0);
    }
    @Test void providerControlsAndMalformedUnicodeFailClosedOnMapOnly(){
        keyword.set(response(PLACE.replace("합성 카페","합성\\n카페")));
        assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_PROVIDER_FAILED));
        keyword.set(EMPTY);address.set(address("\\ud800"));
        assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_PROVIDER_FAILED));
    }
    @Test void malformedKeywordRowsNeverBecomeAddressFallbackOrPartialSuccess(){
        for(String body:List.of(response("null"),response(PLACE+",null"),response(PLACE.replace("https://place.map.kakao.com/811","https://invalid.example/811")),
                response(PLACE.replace("\"37\"","\"37.1234567890123456\"")),response(PLACE.replace("\"37\"","\"1e-100000000\"")))) {
            keyword.set(body);assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_PROVIDER_FAILED));
        }
        assertThat(requests).hasSize(5);assertThat(requests).allMatch(uri->uri.getPath().endsWith("keyword.json"));
        keyword.set(EMPTY);address.set(address("합성").replace("\"37\"","\"1e-100000000\""));
        assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_PROVIDER_FAILED));
    }
    @Test void proofPurposeIsIsolatedFromInstagramSelectionProofs(){
        var keyring=PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test");
        var manual=new ManualPlaceSearchProofService(keyring,CLOCK,new SecureRandom());UUID search=UUID.randomUUID();String url="https://www.instagram.com/p/fixture/";
        var candidate=new ManualPlaceSearchUseCase.Candidate("ms:"+search+":kakao:811","KAKAO","811","합성",null,null,null,null,"서울",null,new java.math.BigDecimal("127"),new java.math.BigDecimal("37"),"https://place.map.kakao.com/811",1,"NOT_CONSTRAINED");
        var old=manual.issue(OWNER,url,search,CLOCK.instant().getEpochSecond(),List.of(candidate));
        assertThat(proofs.verify(OWNER,old.token(),"map:"+search+":place:811")).isEqualTo(new VerifyMapPlaceSelectionUseCase.Rejected(VerifyMapPlaceSelectionUseCase.Reason.INVALID));
        var map=(MapPlaceSearchUseCase.Response)service.search(command());assertThatThrownBy(()->manual.verify(map.selectionProof(),OWNER,url)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void boundedProofAndResponseNeverReturnAnOversizedSuccess(){
        String text="x".repeat(1024);var documents=new ArrayList<Map<String,Object>>();
        for(int n=1;n<=5;n++) {
            String id=Integer.toString(960+n);var row=new LinkedHashMap<String,Object>();
            row.put("id",id);row.put("place_name",text);row.put("category_name",text);row.put("address_name",text);row.put("road_address_name",text);
            row.put("category_group_code","x".repeat(64));row.put("category_group_name","x".repeat(256));row.put("phone","1".repeat(256));
            row.put("x","127");row.put("y","37");row.put("place_url","https://place.map.kakao.com/"+id);documents.add(row);
        }
        keyword.set(new tools.jackson.databind.json.JsonMapper().writeValueAsString(Map.of("meta",Map.of("is_end",true),"documents",documents)));
        assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_RESULT_TOO_LARGE));assertThat(requests).hasSize(1);
    }
    @Test void cancellationAndDelayRespectTheWholeDeadlineAndReleaseTheSharedLane(){
        delayMillis.set(500);long started=System.nanoTime();
        var request=new MapPlaceSearchUseCase.Command(OWNER,"합성 장소",started+400_000_000L,()->false);
        assertThat(service.search(request)).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_TIMED_OUT));assertThat(System.nanoTime()-started).isLessThan(1_000_000_000L);
        assertThat(service.search(new MapPlaceSearchUseCase.Command(OWNER,"합성 장소",System.nanoTime()+8_000_000_000L,()->true))).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_TIMED_OUT));
        assertThat(requests.size()).isLessThanOrEqualTo(1);
    }
    @Test void delayedOverlayAndCancellationReleaseTheSharedUserLane()throws Exception{
        var paid=new SyncExtractionAdmissionService(new PaidAdmissionPolicy(true,10,1,100,100,100,100),operation->new PaidProviderBudgetReservation.Reservation(true,0));
        service.close();service=new MapPlaceSearchService(()->true,paid,coordinator,dispatcher,proofs,()->(owner,ids)->{
            try{Thread.sleep(2000);}catch(InterruptedException cancelled){Thread.currentThread().interrupt();}return Map.of();
        },CLOCK);
        long start=System.nanoTime();var request=new MapPlaceSearchUseCase.Command(OWNER,"합성 장소",start+600_000_000L,()->false);
        assertThat(service.search(request)).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_TIMED_OUT));
        assertThat(System.nanoTime()-start).isLessThan(1_000_000_000L);
        try(var manual=paid.admit(OWNER,PaidExtractionOperation.MANUAL_PLACE_SEARCH)){assertThat(manual).isNotNull();}
        var cancel=new AtomicBoolean();try(var executor=Executors.newSingleThreadExecutor()){
            var pending=executor.submit(()->service.search(new MapPlaceSearchUseCase.Command(OWNER,"합성 장소",System.nanoTime()+8_000_000_000L,cancel::get)));
            Thread.sleep(150);cancel.set(true);assertThat(pending.get(1,TimeUnit.SECONDS)).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_TIMED_OUT));
        }
    }
    @Test void overlayFailureMakesTheWholeSearchUnavailable(){
        var paid=new SyncExtractionAdmissionService(new PaidAdmissionPolicy(true,10,1,100,100,100,100),operation->new PaidProviderBudgetReservation.Reservation(true,0));
        service=new MapPlaceSearchService(()->true,paid,coordinator,dispatcher,proofs,()->(owner,ids)->{throw new IllegalStateException("synthetic read failure");},CLOCK);
        assertThat(service.search(command())).isEqualTo(new MapPlaceSearchUseCase.Rejected(MapPlaceSearchUseCase.Code.MAP_SEARCH_UNAVAILABLE));assertThat(requests).hasSize(1);
    }
}
