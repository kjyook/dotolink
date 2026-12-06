package com.pinpop.placeenrichment.infrastructure.naver;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.GZIPOutputStream;
import com.sun.net.httpserver.*;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class NaverJointAcquisitionTest {
    static final Instant NOW=Instant.parse("2026-10-22T00:00:00Z");
    static final TargetProfile TARGET=new TargetProfile(new Target("합성카페 성수점","서울 성동구 예시로 7 2층",null,"CAFE",NOW),"성수점");
    static final Set<String> FIELDS=Set.of("name","address","menus","prices","category","parking","businessHours","keywords","introduction","photoCandidates");
    static final JsonMapper JSON=JsonMapper.builder().build();
    static String search()throws IOException{return Files.readString(Path.of("src/test/resources/placeenrichment/naver-direct-v1/list-complete.html"));}
    static Map<String,Object> base(String id,String name,String address){return Map.of("id",id,"name",name,"roadAddress",address,"category","카페");}
    static String page(List<Map<String,Object>> rows){return "<html><script>window.__APOLLO_STATE__ = "+JSON.writeValueAsString(Map.of("ROOT_QUERY",Map.of("placeList({\"query\":\"fixture\"})",Map.of("businesses",Map.of("items",rows)))))+";</script></html>";}
    static String mobile(String id,String address){return "<html><script>window.__APOLLO_STATE__ = "+JSON.writeValueAsString(Map.of("ROOT_QUERY",Map.of("placeDetail({\"input\":{\"id\":\""+id+"\"}})",Map.of("base",base(id,"상호의 다른 표기",address),"menus",List.of("라떼6000"),"parkingInfo",Map.of("description","인근 공영주차장 문의"),"businessHours","평일 10:00-18:00","introduction","창가에 야외석이 있어요."))))+";</script></html>";}
    static final class Reservation implements NeutralEnrichmentCallAccess.Reservation {
        final AtomicInteger checks=new AtomicInteger();NeutralEnrichmentCallAccess.Observation result;
        public void beforeDispatch(){checks.incrementAndGet();}public void complete(NeutralEnrichmentCallAccess.Observation value){assertThat(result).isNull();result=value;}public void close(){}
    }
    static final class Server implements AutoCloseable{
        final HttpServer server;final ExecutorService threads=Executors.newVirtualThreadPerTaskExecutor();final JointNaverLoopbackFixture fixture;final AtomicInteger gets=new AtomicInteger();
        Server()throws IOException{server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(threads);fixture=new JointNaverLoopbackFixture(URI.create("http://127.0.0.1:"+server.getAddress().getPort()));}
        void html(String path,String body){server.createContext(path,e->{gets.incrementAndGet();respond(e,200,body.getBytes(StandardCharsets.UTF_8));});}
        void start(){server.start();}
        public void close(){fixture.close();server.stop(0);threads.shutdownNow();}
    }
    static void respond(HttpExchange e,int status,byte[] body)throws IOException{e.getResponseHeaders().set("Content-Type","text/html;charset=UTF-8");e.sendResponseHeaders(status,body.length);e.getResponseBody().write(body);e.close();}
    @Test void twoActualGetsUseObservedIdAndKeepUsefulStringValuesWithoutPhotoMaterial()throws Exception{
        try(var s=new Server()){
            s.html("/naver",search());s.html("/restaurant/101/home",mobile("101","전남 광주시 예시로 7"));s.start();var r=new Reservation();
            try(var evidence=s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),r)){
                assertThat(evidence.selectedId()).isEqualTo("101");assertThat(evidence.documents()).extracting(NaverJointEvidence.Document::sourceId).containsExactly("naver-mobile","naver-search");
                assertThat(evidence.documents().getFirst().values()).anySatisfy(v->{assertThat(v.field()).isEqualTo("menus");assertThat(v.containsQuote("라떼6000")).isTrue();});
                assertThat(evidence.documents().stream().flatMap(d->d.values().stream()).map(NaverJointEvidence.Value::json)).noneMatch(v->v.contains("images.example.org"));
                assertThat(evidence.photoSources()).hasSize(2);assertThat(evidence.failure()).isEqualTo(NaverPlaceObservation.Failure.NONE);
            }
            assertThat(s.gets).hasValue(2);assertThat(r.result.physicalGets()).isEqualTo(2);assertThat(r.result.actualCallCount()).isEqualTo(1);assertThat(r.checks.get()).isGreaterThanOrEqualTo(2);
        }
    }
    @ParameterizedTest @ValueSource(strings={"BLOCKED","ID","CORE"})
    void failedMobileKeepsValidatedSearchWithoutRetry(String failure)throws Exception{
        try(var s=new Server()){
            s.html("/naver",search());s.server.createContext("/restaurant/101/home",e->{s.gets.incrementAndGet();respond(e,failure.equals("BLOCKED")?403:200,mobile(failure.equals("ID")?"202":"101",failure.equals("CORE")?"서울 예시로 8":"서울 예시로 7").getBytes(StandardCharsets.UTF_8));});s.start();var r=new Reservation();
            try(var evidence=s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),r)){
                assertThat(evidence.usable()).isTrue();assertThat(evidence.documents()).extracting(NaverJointEvidence.Document::sourceId).containsExactly("naver-search");
                assertThat(evidence.mobileFailure()).isNotEqualTo(NaverPlaceObservation.Failure.NONE);
            }
            assertThat(s.gets).hasValue(2);assertThat(r.result.physicalGets()).isEqualTo(2);
        }
    }
    private static String mobileBase(Map<String,Object> base) {
        var detail = Map.of("base",base,"menus",List.of("라떼6000"),"topPhotos",List.of(Map.of("url","https://images.example.org/mobile-first.jpg")));
        return "<script>window.__APOLLO_STATE__ = "+JSON.writeValueAsString(Map.of("ROOT_QUERY",Map.of("placeDetail({\"input\":{\"id\":\"101\"}})",detail)))+";</script>";
    }
    @ParameterizedTest @ValueSource(strings={"ABSENT","PARTIAL","ALTERNATE","LOT_WITH_ROAD"})
    void observedIdKeepsMobileFactsAndPhotosWithoutAnotherCompleteRoadAddress(String variant)throws Exception{
        var base=new LinkedHashMap<String,Object>(base("101","다른 상호 표기","서울 예시로 7"));base.remove("roadAddress");
        if(variant.equals("PARTIAL"))base.put("address","서울 성동구");
        if(variant.equals("ALTERNATE"))base.put("address","서울 예시로 7 2층");
        if(variant.equals("LOT_WITH_ROAD")){base.put("roadAddress","서울 예시로 7");base.put("address","서울 중구 태평로1가 1");}
        try(var s=new Server()){
            s.html("/naver",search());s.html("/restaurant/101/home",mobileBase(base));s.start();var r=new Reservation();
            try(var evidence=s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),r)){
                assertThat(evidence.documents()).extracting(NaverJointEvidence.Document::sourceId).containsExactly("naver-mobile","naver-search");
                assertThat(evidence.documents().getFirst().values()).anyMatch(v->v.field().equals("menus")&&v.containsQuote("라떼6000"));
                try(var images=NaverDirectImageCandidates.selectJoint(evidence.photoSources(),List.of(),List.of())){
                    assertThat(images.candidates().getFirst().url().getPath()).isEqualTo("/mobile-first.jpg");
                }
                assertThat(evidence.mobileFailure()).isEqualTo(NaverPlaceObservation.Failure.NONE);
            }
            assertThat(s.gets).hasValue(2);assertThat(r.result.physicalGets()).isEqualTo(2);
        }
    }
    @ParameterizedTest @ValueSource(strings={"roadAddress","address","commonAddress"})
    void observedIdStillRejectsAnExplicitConflictingMobileCore(String field){
        var base=new LinkedHashMap<String,Object>();base.put("id","101");base.put("name","합성카페");base.put(field,"서울 예시로 8");
        assertThatThrownBy(()->NaverJointPlaceDecoder.read(mobileBase(base),TARGET,true,"101",FIELDS,NOW,URI.create("https://m.place.naver.com/restaurant/101/home")))
            .isInstanceOf(NaverJointPlaceDecoder.Unverified.class);
        assertThatThrownBy(()->NaverJointPlaceDecoder.read(mobileBase(base),TARGET,true,null,FIELDS,NOW,URI.create("https://m.place.naver.com/restaurant/101/home")))
            .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void cumulativeRedirectBudgetNeverStartsAFifthGet()throws Exception{
        try(var s=new Server()){
            for(String path:List.of("/naver","/search-hop"))s.server.createContext(path,e->{s.gets.incrementAndGet();e.getResponseHeaders().set("Location",path.equals("/naver")?"/search-hop":"/search-final");e.sendResponseHeaders(302,-1);e.close();});
            s.html("/search-final",search());s.server.createContext("/restaurant/101/home",e->{s.gets.incrementAndGet();e.getResponseHeaders().set("Location","/place/101/home");e.sendResponseHeaders(302,-1);e.close();});s.html("/place/101/home",mobile("101","서울 예시로 7"));s.start();var r=new Reservation();
            try(var evidence=s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),r)){assertThat(evidence.usable()).isTrue();assertThat(evidence.documents()).hasSize(1);}
            assertThat(s.gets).hasValue(4);assertThat(r.result.physicalGets()).isEqualTo(4);assertThat(r.result.outcome()).isEqualTo(NeutralEnrichmentCall.Outcome.RESPONSE_TOO_LARGE);
        }
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void wireAndDecodedBudgetsAreCumulativeAcrossBothDocuments(boolean gzip)throws Exception{
        try(var s=new Server()){
            String padding=" ".repeat(3_200_000);s.html("/naver",search()+padding);
            byte[] body=(mobile("101","서울 예시로 7")+padding).getBytes(StandardCharsets.UTF_8);
            if(gzip){var output=new ByteArrayOutputStream();try(var encoder=new GZIPOutputStream(output)){encoder.write(body);}body=output.toByteArray();}
            byte[] sent=body;s.server.createContext("/restaurant/101/home",e->{s.gets.incrementAndGet();if(gzip)e.getResponseHeaders().set("Content-Encoding","gzip");respond(e,200,sent);});s.start();var r=new Reservation();
            try(var evidence=s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),r)){assertThat(evidence.usable()).isTrue();assertThat(evidence.documents()).hasSize(1);}
            assertThat(s.gets).hasValue(2);assertThat(r.result.outcome()).isEqualTo(NeutralEnrichmentCall.Outcome.RESPONSE_TOO_LARGE);
        }
    }
    @Test void secondDocumentUsesRemainingDeadlineAndRightsStopsBeforePhysicalDispatch()throws Exception{
        try(var s=new Server()){
            s.html("/naver",search());s.server.createContext("/restaurant/101/home",e->{s.gets.incrementAndGet();try{Thread.sleep(1200);respond(e,200,mobile("101","서울 예시로 7").getBytes(StandardCharsets.UTF_8));}catch(InterruptedException stopped){Thread.currentThread().interrupt();e.close();}});s.start();var r=new Reservation();long began=System.nanoTime();
            try(var evidence=s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofMillis(500),r)){assertThat(evidence.usable()).isTrue();}
            assertThat(Duration.ofNanos(System.nanoTime()-began)).isLessThan(Duration.ofSeconds(1));assertThat(r.result.outcome()).isEqualTo(NeutralEnrichmentCall.Outcome.TIMED_OUT);
        }
        try(var s=new Server()){
            s.html("/naver",search());s.start();var denied=new NeutralEnrichmentCallAccess.Reservation(){public void beforeDispatch(){throw new NeutralEnrichmentCallAccess.Stopped(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Reason.CAPABILITY_EXPIRED,true);}public void complete(NeutralEnrichmentCallAccess.Observation v){throw new AssertionError("hard stop not provider failure");}public void close(){}};
            assertThatThrownBy(()->s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),denied)).isInstanceOf(NeutralEnrichmentCallAccess.Stopped.class);assertThat(s.gets).hasValue(0);
        }
    }
    @Test void lotNeighborhoodNumbersAreNotRoadCoresAndFloorSuffixesRemainUsable(){
        for(String lot:List.of("서울 중구 태평로1가 1","서울 종로구 종로1가 24","서울 중구 태평로1동 1"))
            assertThat(NaverJointCoreAddress.read(lot)).as("lot address %s",lot).isEmpty();
        for(String road:List.of("예시로7","서울 예시로 7 2층","서울 예시로 7층","서울 예시로 7호","서울 예시로 7번지"))
            assertThat(NaverJointCoreAddress.same("서울 예시로 7",road)).as("road address %s",road).isTrue();
        assertThat(NaverJointCoreAddress.same("서울 예시로 7-1","서울 예시로 7-1호")).isTrue();
    }
    @Test void sameCoreOverridesSpellingAndRanksMultipleCandidatesDeterministically(){
        for(String name:List.of("다른 상호 표기","합성카페 본점"))try(var capture=NaverJointPlaceDecoder.read(page(List.of(base("101",name,"전남 광주시 예시로 7 8층"))),TARGET,false,null,FIELDS,NOW,URI.create("https://search.naver.com/search.naver"))){assertThat(capture.selectedId()).isEqualTo("101");}
        var rows=List.of(base("111","상호 표기","서울 예시로 7"),base("222","합성카페 성수점","서울 예시로 7"));
        try(var capture=NaverJointPlaceDecoder.read(page(rows),TARGET,false,null,FIELDS,NOW,URI.create("https://search.naver.com/search.naver"))){assertThat(capture.selectedId()).isEqualTo("222");}
        var ties=List.of(base("333","같은 표기","서울 예시로 7"),base("444","같은 표기","서울 예시로 7"));
        try(var capture=NaverJointPlaceDecoder.read(page(ties),TARGET,false,null,FIELDS,NOW,URI.create("https://search.naver.com/search.naver"))){assertThat(capture.selectedId()).isEqualTo("333");}
        assertThatThrownBy(()->NaverJointPlaceDecoder.read(page(List.of(base("101","합성카페","서울 예시로 7-1"))),TARGET,false,null,FIELDS,NOW,URI.create("https://search.naver.com/search.naver"))).isInstanceOf(NaverJointPlaceDecoder.Unverified.class);
        assertThatThrownBy(()->NaverJointPlaceDecoder.read(page(List.of(base("101","합성카페","서울 예시로 7"),base("101","합성카페","서울 예시로 8"))),TARGET,false,null,FIELDS,NOW,URI.create("https://search.naver.com/search.naver"))).isInstanceOf(NaverJointPlaceDecoder.Unverified.class);
    }

    private static void redirect(Server server,String path,String destination) {
        server.server.createContext(path,e->{server.gets.incrementAndGet();e.getResponseHeaders().set("Location",destination);e.sendResponseHeaders(302,-1);e.close();});
    }
    @Test void actualRedirectTargetsOwnBothDocumentAndPhotoDigestsWhileMobileKeepsPriority()throws Exception {
        try(var s=new Server()) {
            redirect(s,"/naver","/search-final");s.html("/search-final",search());
            redirect(s,"/restaurant/101/home","/place/101/home");s.html("/place/101/home",mobileBase(base("101","합성카페","서울 예시로 7")));
            s.start();var reservation=new Reservation();
            URI origin=URI.create("http://127.0.0.1:"+s.server.getAddress().getPort());
            try(var evidence=s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),reservation)) {
                assertThat(evidence.documents()).extracting(NaverJointEvidence.Document::pageDigest).containsExactly(
                    NaverJointPlaceDecoder.digest(origin.resolve("/place/101/home")),NaverJointPlaceDecoder.digest(origin.resolve("/search-final")));
                assertThat(evidence.photoSources()).extracting(NaverPlaceObservation::pageDigest).containsExactly(
                    NaverJointPlaceDecoder.digest(origin.resolve("/place/101/home")),NaverJointPlaceDecoder.digest(origin.resolve("/search-final")));
                assertThat(evidence.photoSources()).extracting(NaverPlaceObservation::photoOrigin).containsExactly("https://m.place.naver.com","https://search.naver.com");
                try(var images=NaverDirectImageCandidates.selectJoint(evidence.photoSources(),List.of(),List.of())) {
                    assertThat(images.candidates().getFirst().url().getPath()).isEqualTo("/mobile-first.jpg");
                }
            }
            assertThat(s.gets).hasValue(4);assertThat(reservation.result.physicalGets()).isEqualTo(4);
            assertThat(reservation.result.actualCallCount()).isEqualTo(1);
        }
    }
    private static String mixedSearch(Map<String,Object> list,Map<String,Object> detailBase) {
        var detail=Map.of("base",detailBase,"menus",List.of("복사본메뉴9999"));
        return "<script>window.__APOLLO_STATE__ = "+JSON.writeValueAsString(Map.of("ROOT_QUERY",Map.of(
            "placeList({\"query\":\"fixture\"})",Map.of("businesses",Map.of("items",List.of(list))),
            "placeDetail({\"input\":{\"id\":\"101\"}})",detail)))+";</script>";
    }
    @ParameterizedTest @ValueSource(strings={"ABSENT","PARTIAL"})
    void addresslessSearchCopyDoesNotVetoTheCoreMatchedListOrItsMobileRequest(String variant)throws Exception {
        var list=new LinkedHashMap<String,Object>(base("101","합성카페","서울 예시로 7"));
        list.put("menus",List.of("목록라떼6000"));list.put("topPhotos",List.of(Map.of("url","https://images.example.org/list-preserved.jpg")));
        var detail=new LinkedHashMap<String,Object>();detail.put("id","101");detail.put("name","다른 표기");
        if(variant.equals("PARTIAL"))detail.put("address","서울 성동구");
        for(boolean mobileSucceeds:List.of(false,true))try(var s=new Server()) {
            s.html("/naver",mixedSearch(list,detail));
            s.server.createContext("/restaurant/101/home",e->{s.gets.incrementAndGet();respond(e,mobileSucceeds?200:403,mobileBase(base("101","합성카페","서울 예시로 7")).getBytes(StandardCharsets.UTF_8));});
            s.start();var reservation=new Reservation();
            try(var evidence=s.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),reservation)) {
                assertThat(evidence.usable()).isTrue();assertThat(evidence.selectedId()).isEqualTo("101");
                var search=evidence.documents().stream().filter(d->d.sourceId().equals("naver-search")).findFirst().orElseThrow();
                assertThat(search.values()).anyMatch(v->v.field().equals("menus")&&v.containsQuote("목록라떼6000"));
                assertThat(search.values()).noneMatch(v->v.containsQuote("복사본메뉴9999"));
                assertThat(evidence.photoSources().getLast().photos().getFirst().variants().getFirst().url().getPath()).isEqualTo("/list-preserved.jpg");
                assertThat(evidence.documents()).hasSize(mobileSucceeds?2:1);
            }
            assertThat(s.gets).hasValue(2);assertThat(reservation.result.physicalGets()).isEqualTo(2);
        }
    }
    @ParameterizedTest @ValueSource(strings={"roadAddress","address","commonAddress"})
    void aSameIdSearchCopyStillCannotContradictTheMatchedAddress(String field) {
        var detail=new LinkedHashMap<String,Object>();detail.put("id","101");detail.put("name","합성카페");detail.put(field,"서울 예시로 8");
        assertThatThrownBy(()->NaverJointPlaceDecoder.read(mixedSearch(base("101","합성카페","서울 예시로 7"),detail),TARGET,false,null,FIELDS,NOW,URI.create("https://search.naver.com/search.naver")))
            .isInstanceOf(NaverJointPlaceDecoder.Unverified.class);
    }
    @Test void missingSameIdAddressCannotSelectAnIdWithoutAnInitialCoreMatch() {
        assertThatThrownBy(()->NaverJointPlaceDecoder.read(mixedSearch(base("101","합성카페","서울 예시로 8"),Map.of("id","101","name","합성카페")),TARGET,false,null,FIELDS,NOW,URI.create("https://search.naver.com/search.naver")))
            .isInstanceOf(NaverJointPlaceDecoder.Unverified.class);
    }

}
