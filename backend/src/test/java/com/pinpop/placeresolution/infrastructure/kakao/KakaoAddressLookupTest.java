package com.pinpop.placeresolution.infrastructure.kakao;

import static org.assertj.core.api.Assertions.*;
import java.net.http.HttpClient;
import java.time.Duration;
import com.pinpop.placeresolution.application.port.out.lookup.*;
import org.junit.jupiter.api.Test;

class KakaoAddressLookupTest {
    private static PlaceLookupCommand command(String query) {
        return new PlaceLookupCommand(query, Duration.ofSeconds(8), () -> false,
                PlaceLookupCommand.RELATIVE_BUDGET, System::nanoTime, PlaceLookupCommand.Kind.ADDRESS);
    }
    @Test void explicitAddressCallsOneExactGeocoderAndProducesOnlyLocations() throws Exception {
        try (var stub = new KakaoStubServer(); var transport = new JdkKakaoHttpTransport(
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build())) {
            stub.enqueue(200, """
                {"meta":{"is_end":false},"documents":[
                  {"x":"128.123","y":"35.1","road_address":{"address_name":"대구 남구 테스트로 12"},"address":{"address_name":"대구 남구 테스트동 1"}},
                  {"x":"129","y":"36","road_address":null,"address":{"address_name":"대구 남구 테스트동 2"}},
                  {"x":"181","y":"36","address":{"address_name":"잘못된 위치"}},
                  {"x":"128.1","y":"35.1","address":{"address_name":"잘못된\\n주소"}},
                  {"x":"128.1234567890123456","y":"35.1","address":{"address_name":"잘못된 정밀도"}}
                ]}
                """);
            var adapter = new KakaoPlaceLookupAdapter(transport, stub.baseUri(), "synthetic-test-key");
            var result = adapter.lookup(command("대구 남구 테스트로 12"));
            assertThat(result).isInstanceOf(PlaceLookupResult.AddressDelivered.class);
            var locations = ((PlaceLookupResult.AddressDelivered) result).locations();
            assertThat(locations).hasSize(2);
            assertThat(locations.getFirst().address()).isEqualTo("대구 남구 테스트로 12");
            assertThat(locations.getFirst().longitude()).isEqualTo("128.123000000000000");
            assertThat(locations.get(1).address()).isEqualTo("대구 남구 테스트동 2");
            assertThat(stub.requests()).hasSize(1);
            assertThat(stub.requests().getFirst().uri().getPath()).isEqualTo("/v2/local/search/address.json");
            assertThat(stub.requests().getFirst().uri().getRawQuery()).endsWith("&page=1&size=5&analyze_type=exact");
            assertThat(result.toString()).doesNotContain("테스트", "128");
            assertThat(adapter.lookup(command("a".repeat(1025)))).isInstanceOf(PlaceLookupResult.QueryRejected.class);
            assertThat(stub.requests()).hasSize(1);
        }
    }
    @Test void emptyMalformedDuplicateAndProviderErrorsNeverFabricateLocations() throws Exception {
        try (var stub = new KakaoStubServer(); var transport = new JdkKakaoHttpTransport(
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build())) {
            var adapter = new KakaoPlaceLookupAdapter(transport, stub.baseUri(), "synthetic-test-key");
            stub.enqueue(200, "{\"meta\":{\"is_end\":true},\"documents\":[]}");
            assertThat(((PlaceLookupResult.AddressDelivered) adapter.lookup(command("a".repeat(1024)))).locations()).isEmpty();
            for (String body : new String[]{"{}", "{\"meta\":{\"is_end\":true},\"documents\":[],\"documents\":[]}",
                    "{\"meta\":{\"is_end\":true},\"documents\":[{},{},{},{},{},{}]}"}) {
                stub.enqueue(200, body);
                assertThat(adapter.lookup(command("주소"))).isInstanceOf(PlaceLookupResult.Failed.class);
            }
            stub.enqueue(429, "{}");
            var failure = (PlaceLookupResult.Failed) adapter.lookup(command("주소"));
            assertThat(failure.failure().reason()).isEqualTo(PlaceLookupFailure.Reason.RATE_LIMITED);
            assertThat(stub.requests()).hasSize(5);
        }
    }
}
