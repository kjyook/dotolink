package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonEndpointPolicyTest {
    private final ComparisonEndpointPolicy policy=new ComparisonEndpointPolicy(Map.of(
        "apify","fixture-apify","gemini","fixture-gemini","naver-local","fixture-local","tavily","fixture-extract"),
        "0.0.798",new BigDecimal("0.01"),"gemini-3.5-flash-lite");
    private HttpRequest request(Long seconds,int bodyTimeout)throws Exception {
        var body=new ObjectMapper().writeValueAsBytes(Map.of("urls",java.util.List.of("https://search.naver.com/search.naver?query=fixture"),
            "extract_depth","basic","format","markdown","timeout",bodyTimeout,
            "include_usage",true,"include_images",false,"include_favicon",false));
        var builder=HttpRequest.newBuilder(URI.create("https://api.tavily.com/extract"))
            .header("Authorization","Bearer fixture-extract").POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if(seconds!=null)builder.timeout(Duration.ofSeconds(seconds));
        return builder.build();
    }
    @Test void originalRequestTimeoutDeterminesExactCurrentTavilyBody()throws Exception {
        for(long seconds:new long[]{11,12,90}) {
            int expected=(int)Math.max(1,Math.min(20,seconds-2));
            assertEquals(ComparisonHttpAdmission.Operation.TAVILY_EXTRACT,policy.classify("tavily",request(seconds,expected),null));
        }
    }
    @Test void mismatchedOrMissingOriginalTimeoutIsRejected()throws Exception {
        assertThrows(IOException.class,()->policy.classify("tavily",request(11L,10),null));
        assertThrows(IOException.class,()->policy.classify("tavily",request(12L,9),null));
        assertThrows(IOException.class,()->policy.classify("tavily",request(null,10),null));
    }
    private HttpRequest create(String maximum) {
        return HttpRequest.newBuilder(URI.create("https://api.apify.com/v2/acts/apify~instagram-scraper/runs"
            +"?build=0.0.798&timeout=45&waitForFinish=5&maxTotalChargeUsd="+maximum+"&restartOnError=false"))
            .header("Authorization","Bearer fixture-apify").POST(HttpRequest.BodyPublishers.ofString("{}")).build();
    }
    @Test void apifyCreateUsesTheReviewedOneCentCap()throws Exception {
        assertEquals(ComparisonHttpAdmission.Operation.CREATE,policy.classify("apify",create("0.01"),null));
        assertThrows(IOException.class,()->policy.classify("apify",create("0.05"),null));
    }
}
