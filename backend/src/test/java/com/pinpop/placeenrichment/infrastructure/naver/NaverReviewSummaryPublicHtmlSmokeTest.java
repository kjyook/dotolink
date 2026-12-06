package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

/** Opt-in public read-only smoke. Never persists HTML, reviews, provider URLs or model output. */
@EnabledIfEnvironmentVariable(named="PINPOP_NAVER_REVIEW_HTML_SMOKE",matches="1")
class NaverReviewSummaryPublicHtmlSmokeTest {
    @Test void observesThreeSelectedPlacesWithProductionTransportAndV5Projection()throws Exception{
        var inputs=List.of(new String[]{"런던베이글뮤지엄 안국점","서울 종로구 북촌로4길 20"},new String[]{"이재모피자 본점","부산 중구 광복중앙로 31"},new String[]{"우래옥","서울 중구 창경궁로 62-29"});
        var results=new ArrayList<Map<String,Object>>();var total=new AtomicInteger();long start=System.nanoTime();
        var executor=Executors.newFixedThreadPool(2);
        try {
            var transport=new NaverPublicHttpTransport(executor);
            for(var input:inputs){
                assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofSeconds(90));
                var row=new LinkedHashMap<String,Object>();row.put("name",input[0]);var budget=new NaverPublicHttpTransport.Budget(Duration.ofSeconds(15));
                var target=new MapFirstSourceSelection.TargetProfile(new MapFirstTypes.Target(input[0],input[1],null,null,Instant.now().truncatedTo(ChronoUnit.SECONDS)),null);
                String id=null;var fields=Set.of("name","address","category","menus","prices","parking","businessHours","keywords","introduction","photoCandidates","htmlDocument");
                try {
                    try(var doc=transport.fetchSearch(NaverDirectIdentity.searchUri(target.target()),budget,()->{})){
                        var scan=NaverMinimalState.read(doc.html(),false);row.put("searchShape",scan.reason().name());
                        try(var capture=NaverJointPlaceDecoder.readReviews(doc.html(),target,false,null,fields,Instant.now().truncatedTo(ChronoUnit.SECONDS),doc.page(),scan)){
                            id=capture.selectedId();counts(row,"search",capture.document().reviewMaterial());
                        }
                    }
                    try(var doc=transport.fetchMobile(URI.create("https://m.place.naver.com/restaurant/"+id+"/home"),id,budget,()->{})){
                        var scan=NaverMinimalState.read(doc.html(),true);row.put("mobileShape",scan.reason().name());
                        try(var capture=NaverJointPlaceDecoder.readReviews(doc.html(),target,true,id,fields,Instant.now().truncatedTo(ChronoUnit.SECONDS),doc.page(),scan)){counts(row,"mobile",capture.document().reviewMaterial());}
                    }
                    row.put("result","OBSERVED");
                }catch(NaverPublicHttpTransport.Failure failure){row.put("result",failure.reason().name());}
                catch(RuntimeException failure){row.put("result","PROJECTION_UNAVAILABLE");}
                row.put("physicalGets",budget.gets());total.addAndGet(budget.gets());results.add(row);
            }
        } finally {executor.shutdownNow();assertThat(executor.awaitTermination(5,TimeUnit.SECONDS)).isTrue();}
        assertThat(total.get()).isLessThanOrEqualTo(12);assertThat(results).hasSize(3);
        var process=new ProcessBuilder("git","rev-parse","HEAD").redirectErrorStream(true).start();String sha=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).strip();assertThat(process.waitFor()).isZero();
        var report=Map.of("sourceSha",sha,"parser","naver-public-html.v5","observations",results,"physicalGets",total.get(),"activeSeconds",Duration.ofNanos(System.nanoTime()-start).toSeconds(),"rawRetained",false,"modelCalls",0,"tavilyCalls",0,"imageDownloads",0,"databaseWrites",0);
        var output=Path.of("build","naver-review-public-html-smoke.json");Files.createDirectories(output.getParent());Files.writeString(output,JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(report));
        System.out.println("NaverReviewSummaryPublicHtmlSmoke: cases="+results.size()+", gets="+total.get()+", observed="+results.stream().filter(r->r.get("result").equals("OBSERVED")).count()+", rawRetained=false");
    }
    static void counts(Map<String,Object> row,String prefix,NaverReviewMaterial material){row.put(prefix+"Reviews",material.visitorReviews().size());row.put(prefix+"Statistics",material.visitorReviewStats()!=null);row.put(prefix+"PlaceKeywords",material.placeKeywords().size());row.put(prefix+"VisibleSection",material.visibleReviewSection()!=null);row.put(prefix+"DroppedBranches",material.droppedBranches());}
}
