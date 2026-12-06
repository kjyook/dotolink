package com.pinpop.placeenrichment.infrastructure.naver;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.net.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class NaverDirectObservationAdapterTest {
    @Test void observedTransportFailureCanBeStoredWithoutMasqueradingAsAnUnknownReservation() {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var transport = new NaverPublicHttpTransport(executor, uri -> { throw new IOException("synthetic transport"); }, new DnsResolver() {
                public InetAddress[] resolve(String host) { throw new AssertionError("no DNS call"); }
                public String resolveCanonicalHostname(String host) { throw new AssertionError("no DNS call"); }
            });
            Instant now = Instant.parse("2026-10-17T00:00:00Z");
            var adapter = new NaverDirectObservationAdapter(transport, new NaverPublicPlaceParser(), Clock.fixed(now, ZoneOffset.UTC));
            var observed = new AtomicReference<NeutralEnrichmentCallAccess.Observation>();
            var reservation = new NeutralEnrichmentCallAccess.Reservation() {
                public void beforeDispatch() { }
                public void complete(NeutralEnrichmentCallAccess.Observation value) { observed.set(value); }
                public void close() { }
            };
            try (var result = adapter.observe(new TargetProfile(new Target("합성식당", "서울 종로구 예시로 1", null, "FOOD", now), null), Set.of("name", "address"), Duration.ofSeconds(1), reservation)) {
                assertThat(result.failure()).isEqualTo(NaverPlaceObservation.Failure.UNAVAILABLE);
                assertThat(observed.get().outcome()).isEqualTo(NeutralEnrichmentCall.Outcome.TRANSPORT_FAILED);
                assertThat(observed.get().physicalGets()).isZero();
                assertThatCode(() -> new NeutralEnrichmentCall(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP, 0,
                    observed.get().outcome(), observed.get().durationMillis(), null, null, null, null, null, null,
                    BigDecimal.ZERO, null, List.of(UUID.randomUUID()))).doesNotThrowAnyException();
            }
        }
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"loc,V1", "nmb,V1", "loc,V2", "nmb,V2"})
    void wholeLoopbackBootstrapReachesTheProductionParserUnaltered(String namespace, com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion version) throws Exception {
        String base = "\"id\":\"101\",\"name\":\"합성식당\",\"roadAddress\":\"서울 종로구 예시로 1\",\"imageUrl\":\"https://images.example.org/store.jpg\"";
        String record = namespace.equals("loc") ? "\"placeList\":{\"businesses\":{\"items\":[{" + base + "}]}}"
            : "\"placeDetail\":{\"base\":{" + base + "}}";
        String html = NaverApolloStateTest.envelope(namespace, "{\"ROOT_QUERY\":{" + record + "}}");
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        var requests = new AtomicInteger(); var dispatchChecks = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var handlers = Executors.newSingleThreadExecutor(); var workers = Executors.newSingleThreadExecutor()) {
            server.setExecutor(handlers);
            server.createContext("/", request -> {
                requests.incrementAndGet(); request.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
                request.sendResponseHeaders(200, bytes.length);
                try (var body = request.getResponseBody()) { body.write(bytes); }
                finally { request.close(); }
            }); server.start();
            try {
                URI fixture = URI.create("http://fixture.invalid:" + server.getAddress().getPort() + "/");
                var actualHttp = new NaverPublicHttpTransport(workers, uri -> {
                    if (!uri.equals(fixture)) throw new IOException("unexpected loopback target");
                }, new DnsResolver() {
                    public InetAddress[] resolve(String host) throws UnknownHostException {
                        return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
                    }
                    public String resolveCanonicalHostname(String host) { return host; }
                });
                Instant now = Instant.parse("2026-10-19T00:00:00Z");
                var target = new TargetProfile(new Target("합성식당", "서울 종로구 예시로 1", null, "FOOD", now), null);
                Set<String> fields = Set.of("name", "address", "photoCandidates");
                // Test-only request binding. The real HTTP body is neither rebuilt nor replaced.
                var requestBinding = mock(NaverPublicHttpTransport.class);
                when(requestBinding.fetch(any(), any(), any())).thenAnswer(call -> {
                    assertThat((URI) call.getArgument(0)).isEqualTo(NaverDirectIdentity.searchUri(target.target()));
                    return actualHttp.fetch(fixture, call.getArgument(1), call.getArgument(2));
                });
                var parser = spy(new NaverPublicPlaceParser());
                var adapter = new NaverDirectObservationAdapter(requestBinding, parser, Clock.fixed(now, ZoneOffset.UTC));
                var observation = new AtomicReference<NeutralEnrichmentCallAccess.Observation>();
                var reservation = new NeutralEnrichmentCallAccess.Reservation() {
                    public void beforeDispatch() { dispatchChecks.incrementAndGet(); }
                    public void complete(NeutralEnrichmentCallAccess.Observation value) { observation.set(value); }
                    public void close() { }
                };
                try (var result = adapter.observe(target, fields, Duration.ofSeconds(3), reservation, version)) {
                    assertThat(result.usable()).isTrue(); assertThat(result.photos()).hasSize(1);
                    assertThat(result.layout()).isEqualTo(namespace.equals("loc") ? NaverPlaceObservation.Layout.LIST_ONLY : NaverPlaceObservation.Layout.DETAIL_ONLY);
                    verify(parser).parse(eq(html), eq(target), eq(now), eq(fixture), eq(fields), eq(version));
                    assertThat(requests).hasValue(1); assertThat(dispatchChecks).hasValue(2);
                    assertThat(observation.get().outcome()).isEqualTo(NeutralEnrichmentCall.Outcome.SUCCEEDED);
                    assertThat(observation.get().physicalGets()).isEqualTo(1);
                    assertThat(observation.get().decodedBytes()).isEqualTo(bytes.length);
                }
            } finally { server.stop(0); }
        }
    }

}
