package com.pinpop.opsobservability.infrastructure.price;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProviderPriceBookTest {
    private final Instant from=Instant.parse("2026-10-09T15:00:00Z");
    @Test void defaultPricesUseObservationTimeAndAllFourTokenKindsExactlyOnce() {
        var prices=ProviderPriceBook.load(null);
        assertThat(prices.valid()).isTrue();
        var units=Map.of("input_uncached_token",new BigDecimal("1000"),"input_cached_token",new BigDecimal("200"),
                "output_token",new BigDecimal("100"),"thinking_token",new BigDecimal("50"));
        assertThat(prices.estimate("gemini","generate_content","gemini-3.5-flash-lite",units,from))
                .containsEntry("public-20261010",new BigDecimal("0.00068100"));
        assertThat(prices.estimate("gemini","generate_content","gemini-3.5-flash-lite",units,from.minusNanos(1))).isNull();
        for(String op:java.util.List.of("research_run","search","extract"))
            assertThat(prices.estimate("tavily",op,"none",Map.of("credit",new BigDecimal("4")),from))
                    .containsEntry("public-20261010",new BigDecimal("0.032"));
        assertThat(prices.estimate("kakao","keyword_search","none",Map.of("request",BigDecimal.ONE),from)).isNull();
    }
    @Test void exactHalfOpenBoundariesDifferentUnitsAndVersionChanges() {
        var book=parse("{\"schemaVersion\":1,\"prices\":["+row("v1","0.01","2026-10-10T00:00:00Z","2026-11-01T00:00:00Z")+","+row("v2","0.02","2026-11-01T00:00:00Z",null)+"]}");
        assertThat(book.valid()).isTrue();
        assertThat(book.estimate("tavily","search","none",Map.of("credit",BigDecimal.ONE),Instant.parse("2026-10-31T23:59:59.999999999Z"))).containsEntry("v1",new BigDecimal("0.01"));
        assertThat(book.estimate("tavily","search","none",Map.of("credit",BigDecimal.ONE),Instant.parse("2026-11-01T00:00:00Z"))).containsEntry("v2",new BigDecimal("0.02"));
    }
    @Test void malformedDuplicateOverlappingUnboundedAndUnknownInputsAreInvalid() {
        String row=row("v1","0.008","2026-10-10T00:00:00Z",null);
        for(String json:java.util.List.of("{\"schemaVersion\":1,\"schemaVersion\":1,\"prices\":[]}",
                "{\"schemaVersion\":4294967297,\"prices\":[]}","{\"schemaVersion\":1,\"prices\":[]} {}",
                "{\"schemaVersion\":1,\"prices\":["+row+","+row+"]}",
                "{\"schemaVersion\":1,\"prices\":["+row.replace("0.008","-1")+"]}",
                "{\"schemaVersion\":1,\"prices\":["+row.replace("0.008","NaN")+"]}",
                "{\"schemaVersion\":1,\"prices\":["+row.replace("search","unknown")+"]}",
                "{\"schemaVersion\":1,\"prices\":["+row.replace("2026-10-10T00:00:00Z","2026-10-10T00:00:00+09:00")+"]}")) assertThat(parse(json).valid()).as(json).isFalse();
        assertThat(ProviderPriceBook.parse(new byte[65537]).valid()).isFalse();
        assertThat(ProviderPriceBook.parse(new byte[]{(byte)0xc3,0x28}).valid()).isFalse();
        assertThat(parse("{\"schemaVersion\":1,\"prices\":["+String.join(",",java.util.Collections.nCopies(129,row))+"]}").valid()).isFalse();
        var nine=new java.util.ArrayList<String>();for(int i=0;i<9;i++) nine.add(row("v"+i,"0.008","2026-10-"+String.format("%02d",10+i)+"T00:00:00Z","2026-10-"+String.format("%02d",11+i)+"T00:00:00Z"));
        assertThat(parse("{\"schemaVersion\":1,\"prices\":["+String.join(",",nine)+"]}").valid()).isFalse();
    }
    @Test void invalidOverrideNeverSilentlyUsesDefault(@TempDir java.nio.file.Path temp) throws Exception {
        var override=temp.resolve("prices.json");Files.writeString(override,"invalid");
        assertThat(ProviderPriceBook.load(override.toString()).valid()).isFalse();
        assertThat(ProviderPriceBook.load(temp.resolve("absent.json").toString()).valid()).isFalse();
    }
    private static ProviderPriceBook parse(String json) { return ProviderPriceBook.parse(json.getBytes(StandardCharsets.UTF_8)); }
    private static String row(String version,String usd,String from,String until) {
        return "{\"version\":\""+version+"\",\"effectiveFrom\":\""+from+"\","+(until==null ? "" : "\"effectiveUntil\":\""+until+"\",")+
                "\"provider\":\"tavily\",\"operation\":\"search\",\"model\":\"none\",\"unit\":\"credit\",\"usdPerUnit\":\""+usd+"\",\"sourceUrl\":\"https://docs.tavily.com/documentation/api-credits\",\"basis\":\"public_list\"}";
    }
}
