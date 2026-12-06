package com.pinpop.extractionjob.benchmark.comparison;

import java.net.http.*;
import java.time.Duration;
import java.util.Map;
import com.pinpop.extractionjob.benchmark.CapacityComparisonProviders;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonFaultScriptsTest {
    @Test void closedFaultsUseActualLoopbackStatusWithoutOutboundCalls()throws Exception{
        var plan=new ObjectMapper().readTree("{\"providerConcurrentCap\":{\"apify\":1,\"gemini\":1,\"naver-local\":1,\"tavily\":1},\"providerDelayMillis\":{\"apify\":0,\"gemini\":0,\"naver-local\":0,\"tavily\":0}}");
        try(var client=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()){
            for(var entry:Map.of(ComparisonFaultScripts.Case.CREATE_401,401,ComparisonFaultScripts.Case.CREATE_403,403,ComparisonFaultScripts.Case.CREATE_429,429).entrySet()){
                try(var fixture=new CapacityComparisonProviders(plan,()->{},entry.getKey())){
                    String body=new ObjectMapper().writeValueAsString(Map.of("directUrls",java.util.List.of(ComparisonFaultScripts.source(entry.getKey(),0))));
                    var response=client.send(HttpRequest.newBuilder(fixture.origin().resolve("/v2/acts/fixture/runs")).timeout(Duration.ofSeconds(3)).POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.discarding());
                    assertEquals(entry.getValue(),response.statusCode());assertEquals(1,fixture.counts().get("apify.create"));assertFalse(fixture.counts().containsKey("gemini.generate"));
                }
            }
        }
        assertThrows(IllegalArgumentException.class,()->ComparisonFaultScripts.parse("unbounded"));
    }
}
