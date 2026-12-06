package com.pinpop.placeresolution.infrastructure.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Kind.*;
import static com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic.Code.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Kind;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic.Code;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class DiscoveryErrorProtocolTest {
    record Example(Kind kind, int http, String body, Code code, boolean retryable) { }
    static Stream<Example> officialTuples() {
        return Stream.of(
            local(400,"SE01",QUERY_REJECTED,false), local(400,"SE02",DISPLAY_REJECTED,false),
            local(400,"SE03",START_REJECTED,false), local(400,"SE04",SORT_REJECTED,false),
            local(404,"SE05",ENDPOINT_INVALID,false), local(400,"SE06",ENCODING_REJECTED,false), local(500,"SE99",UPSTREAM_SYSTEM_ERROR,true),
            gateway(NAMED_SEARCH,300,"300",ENDPOINT_INVALID,false), gateway(NAMED_SEARCH,400,"400",REQUEST_REJECTED,false),
            gateway(NAMED_SEARCH,401,"401",AUTHENTICATION_FAILED,false), gateway(NAMED_SEARCH,401,"200",AUTHENTICATION_FAILED,false),
            gateway(NAMED_SEARCH,403,"403",CALL_FORBIDDEN,false), gateway(NAMED_SEARCH,429,"429",QUOTA_REJECTED,false), gateway(NAMED_SEARCH,500,"500",UPSTREAM_SYSTEM_ERROR,true),
            gateway(ADDRESS_LOCATION,400,"100",REQUEST_REJECTED,false), gateway(ADDRESS_LOCATION,413,"430",REQUEST_TOO_LARGE,false),
            gateway(ADDRESS_LOCATION,401,"200",AUTHENTICATION_FAILED,false), gateway(ADDRESS_LOCATION,401,"210",PERMISSION_DENIED,false),
            gateway(ADDRESS_LOCATION,404,"300",ENDPOINT_INVALID,false), gateway(ADDRESS_LOCATION,429,"400",QUOTA_REJECTED,false),
            gateway(ADDRESS_LOCATION,429,"410",THROTTLED,true), gateway(ADDRESS_LOCATION,429,"420",RATE_LIMITED,true),
            gateway(ADDRESS_LOCATION,503,"500",ENDPOINT_UNAVAILABLE,true), gateway(ADDRESS_LOCATION,504,"510",UPSTREAM_TIMEOUT,true), gateway(ADDRESS_LOCATION,500,"900",UPSTREAM_SYSTEM_ERROR,true),
            new Example(ADDRESS_LOCATION,400,"{\"status\":\"INVALID_REQUEST\",\"errorMessage\":\"private\"}",GEOCODE_REQUEST_REJECTED,false),
            new Example(ADDRESS_LOCATION,500,"{\"status\":\"SYSTEM_ERROR\",\"errorMessage\":\"private\"}",GEOCODE_SYSTEM_ERROR,true));
    }
    @ParameterizedTest @MethodSource("officialTuples")
    void mapsDocumentedSourceEnvelopeHttpAndCodeWithoutExposingMessages(Example example) {
        var actual = DiscoveryErrorProtocol.classify(example.kind(), example.http(), DiscoveryJson.JSON.readTree(example.body()));
        assertThat(actual.diagnostic().code()).isEqualTo(example.code());
        assertThat(actual.diagnostic().retryable()).isEqualTo(example.retryable());
        assertThat(actual.toString()).doesNotContain("private");
        assertThat(DiscoveryErrorProtocol.classify(example.kind(),200,DiscoveryJson.JSON.readTree(example.body())).diagnostic().code()).isEqualTo(PROTOCOL_ERROR);
        assertThat(DiscoveryErrorProtocol.classify(example.kind(),418,DiscoveryJson.JSON.readTree(example.body())).diagnostic().code()).isEqualTo(PROTOCOL_ERROR);
    }
    @Test void sameNumericCodeHasDifferentMeaningForLocalAndMaps() {
        var root = DiscoveryJson.JSON.readTree("{\"error\":{\"errorCode\":\"400\"}}");
        assertThat(DiscoveryErrorProtocol.classify(NAMED_SEARCH,400,root).diagnostic().code()).isEqualTo(REQUEST_REJECTED);
        assertThat(DiscoveryErrorProtocol.classify(ADDRESS_LOCATION,429,root).diagnostic().code()).isEqualTo(QUOTA_REJECTED);
        var wrongSource = DiscoveryJson.JSON.readTree("{\"error\":{\"errorCode\":\"210\"}}");
        assertThat(DiscoveryErrorProtocol.classify(NAMED_SEARCH,401,wrongSource).diagnostic().code()).isEqualTo(UNKNOWN_UPSTREAM_ERROR);
        assertThat(DiscoveryErrorProtocol.classify(NAMED_SEARCH,401,wrongSource).allowlistedCode()).isEqualTo("OTHER");
    }
    @Test void conflictingAndMalformedEnvelopesAreProtocolFailures() {
        for (String body : new String[]{"null", "[]", "{\"error\":{}}", "{\"error\":{\"errorCode\":200}}",
                "{\"error\":{\"errorCode\":\"200\"},\"errorCode\":\"SE01\"}"})
            assertThat(DiscoveryErrorProtocol.classify(NAMED_SEARCH,401,DiscoveryJson.JSON.readTree(body)).diagnostic().code()).isEqualTo(PROTOCOL_ERROR);
    }
    @Test void redirectsDoNotRequireAParseableBodyAndExtractPreservesTypedHttpRetryability() {
        assertThat(DiscoveryErrorProtocol.classify(NAMED_SEARCH,302,null).diagnostic().code()).isEqualTo(REDIRECT_BLOCKED);
        for (int http : new int[]{400,401,403,408,429,432,500,503}) {
            var actual = DiscoveryErrorProtocol.classify(ADDRESS_CANDIDATES,http,null).diagnostic();
            assertThat(actual.code()).isEqualTo(SERP_EXTRACT_FAILED);
            assertThat(actual.retryable()).isEqualTo(http == 429 || http >= 500);
        }
        var missing = DiscoveryErrorProtocol.classify(NAMED_SEARCH,503,DiscoveryJson.JSON.readTree("{}"));
        assertThat(missing.diagnostic().code()).isEqualTo(UNKNOWN_UPSTREAM_ERROR); assertThat(missing.diagnostic().retryable()).isTrue();
    }
    private static Example local(int http,String code,Code expected,boolean retryable) {
        return new Example(NAMED_SEARCH,http,"{\"errorCode\":\""+code+"\",\"errorMessage\":\"private\"}",expected,retryable);
    }
    private static Example gateway(Kind kind,int http,String code,Code expected,boolean retryable) {
        return new Example(kind,http,"{\"error\":{\"errorCode\":\""+code+"\",\"message\":\"private\"}}",expected,retryable);
    }
}
