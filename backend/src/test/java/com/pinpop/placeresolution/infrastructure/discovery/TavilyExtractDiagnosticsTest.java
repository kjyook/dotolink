package com.pinpop.placeresolution.infrastructure.discovery;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.*;
import com.pinpop.placeresolution.application.port.out.observability.TavilyExtractDiagnostic;
import java.util.Map;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class TavilyExtractDiagnosticsTest {
    private static final String ADDRESS="대구 중구 경상감영길 190 2층";
    private static final NaverDiscoveryAdapter.Credentials KEYS=new NaverDiscoveryAdapter.Credentials("hub-id","hub-secret","maps-id","maps-secret","extract-secret");
    static Request request(){return new Request(Kind.ADDRESS_CANDIDATES,ADDRESS,ADDRESS,Long.MAX_VALUE,System::nanoTime,()->false);}
    @Test void failedUrlReasonAndRequestIdSurviveWhileRequestDataAndSecretsNeverReachLogs() {
        String error="Failed to retrieve content "+ADDRESS+" https://search.naver.com/search.naver?query=secret Bearer extract-secret "+"\r\n"+"hub-secret owner@example.test";
        var root=DiscoveryJson.JSON.valueToTree(Map.of("request_id","d7a69018-d78a-428d-8f88-1eab093b467c","results",List.of(),"failed_results",List.of(Map.of("error",error))));
        var detail=TavilyExtractDiagnostics.project(root,request(),KEYS);
        assertThat(detail.reason()).isEqualTo(TavilyExtractDiagnostic.Reason.FETCH_FAILED);assertThat(detail.retryable()).isTrue();assertThat(detail.failedCount()).isOne();assertThat(detail.resultCount()).isZero();
        assertThat(detail.requestId()).isEqualTo("d7a69018-d78a-428d-8f88-1eab093b467c");
        assertThat(detail.message()).contains("Failed to retrieve content").doesNotContain(ADDRESS,"https://","hub-secret","extract-secret","owner@example.test","\n","\r");
    }
    @Test void reflectedCredentialsAndPrivateInputCannotBecomeALoggedRequestId() {
        var request=new Request(Kind.ADDRESS_CANDIDATES,"Private_Cafe","Address_190_2F",Long.MAX_VALUE,System::nanoTime,()->false);
        for(String reflected:List.of("hub-id","hub-secret","maps-id","maps-secret","extract-secret","trace-extract-secret-retry","Private_Cafe","trace-Address_190_2F")) {
            var root=DiscoveryJson.JSON.valueToTree(Map.of("request_id",reflected,"results",List.of(),"failed_results",List.of(Map.of("error","Timeout"))));
            var detail=TavilyExtractDiagnostics.project(root,request,KEYS);
            assertThat(detail.requestId()).as(reflected).isNull();
            assertThat(detail.reason()).isEqualTo(TavilyExtractDiagnostic.Reason.TIMEOUT);
            assertThat(detail.retryable()).isTrue();
        }
    }
    @Test void transientAndPermanentProviderMessagesAreDistinguishedWithoutGuessingAnUnknownFailure() {
        for(String error:List.of("Timed out while fetching URL","Connection unavailable","Too many requests (429)","Access denied (403)","Invalid URL","something unknown")) {
            var root=DiscoveryJson.JSON.valueToTree(Map.of("results",List.of(),"failed_results",List.of(Map.of("error",error))));
            var d=TavilyExtractDiagnostics.project(root,request(),KEYS);
            assertThat(d.retryable()).as(error).isEqualTo(error.startsWith("Timed")||error.startsWith("Connection")||error.startsWith("Too many"));
        }
    }
    @Test void unknownEnglishNamesPartialAddressesCoordinatesAndQueryStatusCodesNeverLeakOrAffectReason() {
        String error="Acme Coffee 190 2F 35.87,128.60 https://search.naver.com/?query=403%20timeout secret@example.test";
        var root=DiscoveryJson.JSON.valueToTree(Map.of("results",List.of(),"failed_results",List.of(Map.of("error",error))));
        var detail=TavilyExtractDiagnostics.project(root,request(),KEYS);
        assertThat(detail.reason()).isEqualTo(TavilyExtractDiagnostic.Reason.UNKNOWN);assertThat(detail.retryable()).isFalse();
        assertThat(detail.message()).isEqualTo("Provider error text redacted");
    }
    @Test void successEmptyMalformedAndHostileDetailsStayBounded() {
        var success=TavilyExtractDiagnostics.project(DiscoveryJson.JSON.valueToTree(Map.of("results",List.of(Map.of()),"failed_results",List.of())),request(),KEYS);
        assertThat(success.reason()).isEqualTo(TavilyExtractDiagnostic.Reason.NONE);assertThat(success.message()).isEmpty();
        assertThat(TavilyExtractDiagnostics.project(null,request(),KEYS).reason()).isEqualTo(TavilyExtractDiagnostic.Reason.UNKNOWN);
        var bad=DiscoveryJson.JSON.valueToTree(Map.of("request_id","https://secret.test/","results",List.of(),"failed_results",List.of(Map.of("error","Failed to retrieve "+"x".repeat(2000)))));
        var detail=TavilyExtractDiagnostics.project(bad,request(),KEYS);assertThat(detail.requestId()).isNull();assertThat(detail.message()).hasSizeLessThanOrEqualTo(512);
        assertThat(detail.toString()).doesNotContain("Failed to retrieve");
    }
}
