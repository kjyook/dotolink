package com.pinpop.placeresolution.infrastructure.discovery;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Kind.*;
import static com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic.Code.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.*;
import com.pinpop.placeresolution.application.port.out.observability.DiscoveryObservation;
import com.pinpop.placeresolution.application.port.out.observability.ProviderUsageObserver;
import com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class NaverDiscoveryAdapterTest {
    private static final NaverDiscoveryAdapter.Credentials KEYS = new NaverDiscoveryAdapter.Credentials("hub-id", "hub-secret", "maps-id", "maps-secret", "extract-secret");
    private static final String LOCAL = "{\"items\":[{\"title\":\"<b>샘플</b> &amp; 카페\",\"roadAddress\":\"서울특별시 중구 세종대로 1\",\"category\":\"카페,디저트>카페\",\"mapx\":\"1269873882\",\"mapy\":\"375666103\",\"link\":\"https://example.test/home\"}]}";
    @Test void actualLoopbackUsesSeparateCredentialsFixedParametersAndOneTimeCoordinateNormalization() throws Exception {
        var count = new AtomicInteger(); var requests = new ArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/", exchange -> {
            count.incrementAndGet(); requests.add(exchange.getRequestURI().toString());
            String key = exchange.getRequestHeaders().getFirst("X-NCP-APIGW-API-KEY");
            boolean local = exchange.getRequestURI().getPath().contains("/search/");
            assertThat(key).isEqualTo(local ? "hub-secret" : "maps-secret");
            assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isNull();
            byte[] body = (local ? LOCAL : "{\"status\":\"OK\",\"addresses\":[{\"roadAddress\":\"경기도 성남시 분당구 불정로 6\",\"x\":\"127.1054328\",\"y\":\"37.3595963\"}]}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body); exchange.close();
        }); server.start();
        try (var transport = new JdkKakaoHttpTransport(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build())) {
            var adapter = new NaverDiscoveryAdapter(transport, endpoints(server.getAddress().getPort()),KEYS,Map.of());
            var local = (Delivered)adapter.discover(request(NAMED_SEARCH,"교동 헤이트커피"),()->{});
            assertThat(local.places().getFirst().name()).isEqualTo("샘플 & 카페");
            assertThat(local.places().getFirst().coordinate().longitude()).isEqualByComparingTo("126.9873882");
            assertThat(local.places().getFirst().coordinate().latitude()).isEqualByComparingTo("37.5666103");
            assertThat(local.places().getFirst().observedPlaceUrl()).isNull(); assertThat(local.places().getFirst().listingId()).isNull();
            var geo = (Delivered)adapter.discover(request(ADDRESS_LOCATION,"분당구 불정로 6"),()->{});
            assertThat(geo.addresses().getFirst().coordinate().longitude()).isEqualByComparingTo("127.1054328");
            assertThat(geo.addresses().getFirst().coordinate().kind()).isEqualTo(CoordinateKind.ADDRESS_GEOCODE);
            assertThat(count).hasValue(2);
            assertThat(requests.getFirst()).endsWith("&display=5&start=1&sort=random&format=json").contains("%EA%B5%90%EB%8F%99%20");
        } finally { server.stop(0); }
    }
    @Test void invalidCoordinateRetainsPlaceAndDocumentsRejectIndividually() {
        var result = (Delivered)adapter(200,LOCAL.replace("375666103","37.5666103"),ProviderUsageObserver.noop()).discover(request(NAMED_SEARCH,"카페"),()->{});
        assertThat(result.places()).hasSize(1); assertThat(result.places().getFirst().coordinate()).isNull();
        var mixed = (Delivered)adapter(200,"{\"items\":[null,{},"+LOCAL.substring(10,LOCAL.length()-2)+"]}",ProviderUsageObserver.noop()).discover(request(NAMED_SEARCH,"카페"),()->{});
        assertThat(mixed.observedCount()).isEqualTo(3); assertThat(mixed.rejectedCount()).isEqualTo(2);
    }
    @Test void errorsCannotMasqueradeAsNormalEmptyAndDuplicateTrailingJsonIsRejected() {
        for (String body : List.of("{\"items\":[],\"error\":{\"errorCode\":\"200\"}}", "{\"items\":[],\"items\":[]}",
                "{\"items\":[]} {}", "{}", "<html>secret</html>")) {
            var result = (Failed)adapter(200,body,ProviderUsageObserver.noop()).discover(request(NAMED_SEARCH,"카페"),()->{});
            assertThat(result.diagnostic().code()).isEqualTo(PROTOCOL_ERROR);
        }
        assertThat(((Delivered)adapter(200,"{\"items\":[]}",ProviderUsageObserver.noop()).discover(request(NAMED_SEARCH,"카페"),()->{})).observedCount()).isZero();
        assertThat(((Failed)adapter(401,"{\"error\":{\"errorCode\":\"200\",\"message\":\"secret\"}}",ProviderUsageObserver.noop()).discover(request(NAMED_SEARCH,"카페"),()->{})).diagnostic().code()).isEqualTo(AUTHENTICATION_FAILED);
    }
    @Test void predispatchDenialCancellationAndExpiredDeadlineDoNotInventDispatchOrObservation() {
        var count = new AtomicInteger();
        KakaoHttpTransport transport = (request,cap)-> { count.incrementAndGet(); return new KakaoBoundedResponse(200,LOCAL.getBytes(StandardCharsets.UTF_8)); };
        var observer = new ProviderUsageObserver() { @Override public Call open(String operation,String model) { count.addAndGet(100); return new Call(){}; } };
        var adapter = new NaverDiscoveryAdapter(transport,NaverDiscoveryAdapter.Endpoints.production(),KEYS,Map.of(NAMED_SEARCH,observer));
        assertThatThrownBy(()->adapter.discover(request(NAMED_SEARCH,"카페"),()->{throw new IllegalStateException("denied");})).isInstanceOf(IllegalStateException.class);
        assertThat(adapter.discover(new Request(NAMED_SEARCH,"카페",null,0,()->0,()->false),()->{})).isInstanceOf(Failed.class);
        assertThat(adapter.discover(new Request(NAMED_SEARCH,"카페",null,100,()->0,()->true),()->{})).isInstanceOf(Cancelled.class);
        assertThat(count).hasValue(0);
    }
    @Test void cancellationAfterRequestConstructionAndTransportEntryExpiryDoNotRecordDispatch(){
        var calls=new AtomicInteger();var dispatches=new AtomicInteger();var opened=new AtomicInteger();
        var observer=new ProviderUsageObserver(){public Call open(String operation,String model){opened.incrementAndGet();return new Call(){};}};
        var adapter=new NaverDiscoveryAdapter((req,cap)->{calls.incrementAndGet();return new KakaoBoundedResponse(200,LOCAL.getBytes(StandardCharsets.UTF_8));},NaverDiscoveryAdapter.Endpoints.production(),KEYS,Map.of(NAMED_SEARCH,observer));
        var checks=new AtomicInteger();
        assertThat(adapter.discover(new Request(NAMED_SEARCH,"카페",null,100,()->0,()->checks.incrementAndGet()>1),dispatches::incrementAndGet)).isInstanceOf(Cancelled.class);
        var timeReads=new AtomicInteger();
        assertThat(adapter.discover(new Request(NAMED_SEARCH,"카페",null,100,()->timeReads.incrementAndGet()<3?0:101,()->false),dispatches::incrementAndGet)).isInstanceOf(Failed.class);
        assertThat(calls).hasValue(0);assertThat(dispatches).hasValue(0);assertThat(opened).hasValue(0);
        assertThat(adapter.discover(request(NAMED_SEARCH,"카페"),dispatches::incrementAndGet)).isInstanceOf(Delivered.class);
        assertThat(calls).hasValue(1);assertThat(dispatches).hasValue(1);assertThat(opened).hasValue(1);
    }
    @Test void dispatchedTerminalIsRecordedOnceAndThrowingSinkCannotChangeSafeResult() {
        var events = new ArrayList<DiscoveryObservation>(); var terminals = new AtomicInteger();
        var observer = new ProviderUsageObserver() { @Override public Call open(String operation,String model) { return new Call(){
            @Override public void discovery(DiscoveryObservation event) { events.add(event); throw new IllegalStateException("logger broken"); }
            @Override public void result(String outcome) { terminals.incrementAndGet(); throw new IllegalStateException("logger broken"); }
        }; } };
        var result = adapter(401,"{\"error\":{\"errorCode\":\"200\",\"message\":\"private key and address\"}}",observer).discover(request(NAMED_SEARCH,"private query"),()->{});
        assertThat(result).isInstanceOf(Failed.class); assertThat(terminals).hasValue(1); assertThat(events).hasSize(1);
        assertThat(events.getFirst().upstreamCode()).isEqualTo("200"); assertThat(events.toString()).doesNotContain("private");
    }
    @Test void naverDispatchesReportOneKnownRequestForSuccessEmptyAndFailureWhileTavilyRetainsCredits(){
        for(var kind:List.of(NAMED_SEARCH,ADDRESS_LOCATION))for(int outcome=0;outcome<5;outcome++){
            var usages=new ArrayList<Map<String,java.math.BigDecimal>>();var terminals=new AtomicInteger();int selected=outcome;
            var observer=new ProviderUsageObserver(){public Call open(String operation,String model){return new Call(){public void usage(Map<String,java.math.BigDecimal> units,boolean complete,String source,java.math.BigDecimal reportedUsd){assertThat(complete).isTrue();assertThat(source).isNull();usages.add(units);}public void result(String result){terminals.incrementAndGet();}};}};
            KakaoHttpTransport transport=(r,c)->{if(selected==4)throw new java.io.IOException("network");String body=selected==2?"{}":selected==3?"invalid":kind==NAMED_SEARCH?(selected==0?LOCAL:"{\"items\":[]}"):"{\"status\":\"OK\",\"addresses\":[]}";return new KakaoBoundedResponse(selected==2?500:200,body.getBytes(StandardCharsets.UTF_8));};
            new NaverDiscoveryAdapter(transport,NaverDiscoveryAdapter.Endpoints.production(),KEYS,Map.of(kind,observer)).discover(request(kind,"검색"),()->{});
            assertThat(usages).containsExactly(Map.of("request",java.math.BigDecimal.ONE));assertThat(terminals).hasValue(1);
        }
        var usages=new ArrayList<Map<String,java.math.BigDecimal>>();var observer=new ProviderUsageObserver(){public Call open(String operation,String model){return new Call(){public void usage(Map<String,java.math.BigDecimal> units,boolean complete,String source,java.math.BigDecimal reportedUsd){usages.add(units);assertThat(complete).isTrue();assertThat(source).isEqualTo("REPORTED");}};}};
        String address="대구 중구 공평동 82-8",query=address+" 카페";
        String markdown=AddressPlaceModuleParserTest.module(address,"",AddressPlaceModuleParserTest.bullet("카페든","카페","123","128.6","35.8"));
        String body=DiscoveryJson.JSON.writeValueAsString(Map.of("results",List.of(Map.of("url","https://search.naver.com/search.naver?query="+AddressPlaceModuleParserTest.encoded(query),"raw_content",markdown)),"failed_results",List.of(),"usage",Map.of("credits",1)));
        new NaverDiscoveryAdapter((r,c)->new KakaoBoundedResponse(200,body.getBytes(StandardCharsets.UTF_8)),NaverDiscoveryAdapter.Endpoints.production(),KEYS,Map.of(ADDRESS_CANDIDATES,observer)).discover(new Request(ADDRESS_CANDIDATES,query,address,System.nanoTime()+ADDRESS_CANDIDATES.budget().toNanos(),System::nanoTime,()->false),()->{});
        assertThat(usages).containsExactly(Map.of("credit",java.math.BigDecimal.ONE));
    }
    @Test void http200FailedUrlRemainsTypedRetryableAndReportedZeroUsageDespiteAThrowingDetailSink() {
        var details=new ArrayList<com.pinpop.placeresolution.application.port.out.observability.TavilyExtractDiagnostic>();
        var usage=new ArrayList<Map<String,java.math.BigDecimal>>();var calls=new AtomicInteger();
        var observer=new ProviderUsageObserver(){public Call open(String operation,String model){return new Call(){
            public void extractDetail(com.pinpop.placeresolution.application.port.out.observability.TavilyExtractDiagnostic detail){details.add(detail);throw new IllegalStateException("sink unavailable");}
            public void usage(Map<String,java.math.BigDecimal> values,boolean complete,String state,java.math.BigDecimal usd){assertThat(complete).isTrue();assertThat(state).isEqualTo("REPORTED");usage.add(values);}
        };}};
        String body=DiscoveryJson.JSON.writeValueAsString(Map.of("results",List.of(),"failed_results",List.of(Map.of("error","Failed to retrieve content")),"usage",Map.of("credits",0),"request_id","provider-request-1"));
        var adapter=new NaverDiscoveryAdapter((r,c)->{calls.incrementAndGet();assertThat(r.timeout().orElseThrow()).isLessThanOrEqualTo(java.time.Duration.ofSeconds(25));return new KakaoBoundedResponse(200,body.getBytes(StandardCharsets.UTF_8));},NaverDiscoveryAdapter.Endpoints.production(),KEYS,Map.of(ADDRESS_CANDIDATES,observer));
        var result=(Failed)adapter.discover(request(ADDRESS_CANDIDATES,"대구 중구 경상감영길 190 2층"),()->{});
        assertThat(result.diagnostic().code()).isEqualTo(SERP_EXTRACT_FAILED);assertThat(result.diagnostic().retryable()).isTrue();assertThat(calls).hasValue(1);
        assertThat(details).singleElement().satisfies(d->{assertThat(d.failedCount()).isOne();assertThat(d.requestId()).isEqualTo("provider-request-1");assertThat(d.message()).isEqualTo("Failed to retrieve content");});
        assertThat(usage).containsExactly(Map.of("credit",java.math.BigDecimal.ZERO));
    }
    @Test void discoveryTimeBudgetsAllowSerpAndLocalHeadroomWithoutExtendingAnAdmittedDeadline() {
        assertThat(ADDRESS_CANDIDATES.budget()).isEqualTo(java.time.Duration.ofSeconds(25));assertThat(NAMED_SEARCH.budget()).isEqualTo(java.time.Duration.ofSeconds(10));
        var remaining=java.time.Duration.ofSeconds(2);var request=new Request(ADDRESS_CANDIDATES,"대구 중구 공평동 82-8","대구 중구 공평동 82-8",System.nanoTime()+remaining.toNanos(),System::nanoTime,()->false);
        var calls=new AtomicInteger();
        var adapter=new NaverDiscoveryAdapter((r,c)->{calls.incrementAndGet();assertThat(r.timeout().orElseThrow()).isLessThanOrEqualTo(remaining);return new KakaoBoundedResponse(200,"{\"results\":[],\"failed_results\":[]}".getBytes(StandardCharsets.UTF_8));},NaverDiscoveryAdapter.Endpoints.production(),KEYS,Map.of());
        adapter.discover(request,()->{});assertThat(calls).hasValue(1);
    }
    @Test void aMissingCredentialHalfDisablesOnlyThatSourceBeforeAdmissionOrNetwork() {
        var credentials=List.of(new NaverDiscoveryAdapter.Credentials("id",null,"maps-id","maps-secret","extract-secret"),
            new NaverDiscoveryAdapter.Credentials(null,"secret","maps-id","maps-secret","extract-secret"));
        for(var missing:credentials){
            var off=new NaverDiscoveryAdapter((r,c)->{throw new AssertionError("missing source dispatched");},NaverDiscoveryAdapter.Endpoints.production(),missing,Map.of());
            assertThat(off.configured(NAMED_SEARCH)).isFalse();
            assertThat(off.configured(ADDRESS_LOCATION)).isTrue();
            assertThat(off.discover(request(NAMED_SEARCH,"fixture"),()->{throw new AssertionError("missing source admitted");})).isInstanceOf(Unavailable.class);
        }
    }
    @Test void endpointAndCredentialBoundariesRejectRemoteOverridesAndControlCharacters() {
        assertThatThrownBy(()->new NaverDiscoveryAdapter.Endpoints(URI.create("https://evil.test/search/v1/local"),NaverDiscoveryAdapter.Endpoints.production().geocode(),NaverDiscoveryAdapter.Endpoints.production().extract())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new NaverDiscoveryAdapter.Credentials("id","secret\r\nheader",null,null,null)).isInstanceOf(IllegalArgumentException.class);
        var off = new NaverDiscoveryAdapter((r,c)->{throw new AssertionError();},NaverDiscoveryAdapter.Endpoints.production(),new NaverDiscoveryAdapter.Credentials(null,null,null,null,null),Map.of());
        assertThat(off.discover(request(NAMED_SEARCH,"카페"),()->{throw new AssertionError();})).isInstanceOf(Unavailable.class);
        assertThat(KEYS.toString()).doesNotContain("hub-secret","maps-secret","extract-secret");
    }
    static Request request(Kind kind,String query) { return new Request(kind,query,kind==ADDRESS_CANDIDATES?query:null,System.nanoTime()+kind.budget().toNanos(),System::nanoTime,()->false); }
    static NaverDiscoveryAdapter adapter(int http,String body,ProviderUsageObserver observer) {
        return new NaverDiscoveryAdapter((r,c)->new KakaoBoundedResponse(http,body.getBytes(StandardCharsets.UTF_8)),NaverDiscoveryAdapter.Endpoints.production(),KEYS,Map.of(NAMED_SEARCH,observer));
    }
    static NaverDiscoveryAdapter.Endpoints endpoints(int port) {
        String origin = "http://127.0.0.1:"+port;
        return new NaverDiscoveryAdapter.Endpoints(URI.create(origin+"/search/v1/local"),URI.create(origin+"/map-geocode/v2/geocode"),URI.create(origin+"/extract"));
    }
}
