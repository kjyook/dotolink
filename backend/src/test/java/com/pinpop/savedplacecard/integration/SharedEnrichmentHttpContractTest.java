package com.pinpop.savedplacecard.integration;

import com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController;
import com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual shared HTTP serializer/strict body reader, independently consumed by the Shared parser. */
class SharedEnrichmentHttpContractTest {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID(),PLACE=UUID.fromString("10000000-0000-5000-8000-000000000001"),ROOT=UUID.randomUUID();
    static final Instant NOW=Instant.parse("2026-10-22T00:00:00Z"),COLLECTED=NOW.minusSeconds(86400),UNTIL=Instant.parse("9999-12-31T23:59:59Z");
    static final String ORIGIN="https://"+"a".repeat(60)+"."+"b".repeat(54)+".test";
    final SharedSavedPlaceEnrichmentUseCase service=mock(SharedSavedPlaceEnrichmentUseCase.class);
    final SharedSavedPlaceEnrichmentController controller;
    SharedEnrichmentHttpContractTest(){
        var beans=new StaticListableBeanFactory();beans.addBean("shared",service);
        controller=new SharedSavedPlaceEnrichmentController(beans.getBeanProvider(SharedSavedPlaceEnrichmentUseCase.class),new org.springframework.mock.env.MockEnvironment().withProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN",ORIGIN),beans.getBeanProvider(com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase.class));
    }
    static UsernamePasswordAuthenticationToken auth(){return new UsernamePasswordAuthenticationToken(new PlaceImageBatch.Principal(OWNER),null,List.of());}
    static MockHttpServletRequest request(byte[] body,boolean lie){
        var request=new MockHttpServletRequest(){@Override public long getContentLengthLong(){return lie?0:super.getContentLengthLong();}};
        request.setContentType("application/json");request.addHeader("X-PinPop-Place-Contract","neutral-v2");request.addHeader("X-PinPop-Enrichment-Contract","shared-place-v1");request.setContent(body);return request;
    }
    @SuppressWarnings("unchecked")
    static ResponseEntity<byte[]> execute(org.springframework.web.context.request.async.WebAsyncTask<ResponseEntity<byte[]>> task)throws Exception{return (ResponseEntity<byte[]>)task.getCallable().call();}
    ResponseEntity<byte[]> query(String body)throws Exception{return execute(controller.query(request(body.getBytes(StandardCharsets.UTF_8),false),auth()));}
    static String body(List<UUID> cards,String projection){return JSON.writeValueAsString(Map.of("cardIds",cards,"projection",projection));}
    static ReadNeutralEnrichmentUseCase.Enrichment graph(int extra){
        var citations=new ArrayList<ReadNeutralEnrichmentUseCase.Citation>();
        for(int i=0;i<5;i++)citations.add(new ReadNeutralEnrichmentUseCase.Citation(new UUID(1,i+1),"NAVER_PLACE_OBSERVATION","NAVER_DIRECT_HTTP","https://"+"a".repeat(240)+".test","a".repeat(64),NOW.minusSeconds(100*86400),null));
        var refs=citations.stream().map(ReadNeutralEnrichmentUseCase.Citation::id).toList();
        var facts=new ArrayList<ReadNeutralEnrichmentUseCase.Fact>();for(int i=0;i<32;i++)facts.add(new ReadNeutralEnrichmentUseCase.Fact(new UUID(2,i+1),"PARKING","가".repeat(1365)+"x",refs.subList(0,3)));
        var fields=new LinkedHashMap<String,ReadNeutralEnrichmentUseCase.FieldState>();for(var name:List.of("MENU","PRICE","PARKING","BUSINESS_HOURS"))fields.put(name,new ReadNeutralEnrichmentUseCase.FieldState(name.equals("PARKING")?"APPLICABLE":"UNKNOWN",name.equals("PARKING")?"PRESENT":"UNKNOWN",name.equals("PARKING")?facts.stream().map(ReadNeutralEnrichmentUseCase.Fact::id).toList():List.of()));
        var keywords=new ArrayList<ReadNeutralEnrichmentUseCase.Keyword>();for(int i=0;i<16;i++)keywords.add(new ReadNeutralEnrichmentUseCase.Keyword(new UUID(3,i+1),"k".repeat(64),refs.subList(0,3)));
        var conflicts=new ArrayList<ReadNeutralEnrichmentUseCase.Conflict>();
        for(int i=0;i<32;i++){var alternatives=new ArrayList<ReadNeutralEnrichmentUseCase.Alternative>();for(int n=0;n<4;n++){int index=i*4+n;alternatives.add(new ReadNeutralEnrichmentUseCase.Alternative("x".repeat(2000+extra/128+(index<extra%128?1:0)),refs.subList(0,3)));}conflicts.add(new ReadNeutralEnrichmentUseCase.Conflict("PARKING",alternatives,null,"UNRESOLVED"));}
        var warnings=java.util.stream.IntStream.range(0,512).mapToObj(i->new ReadNeutralEnrichmentUseCase.Warning("CONFLICT","PARKING")).toList();
        return new ReadNeutralEnrichmentUseCase.Enrichment("PARTIAL","shared-place-enrichment.v1",COLLECTED,"SOURCE_INCOMPLETE",fields,facts,citations,keywords,conflicts,warnings,new ReadNeutralEnrichmentUseCase.Description("가".repeat(200),refs));
    }
    static ReadSharedEnrichmentUseCase.Content content(ReadNeutralEnrichmentUseCase.Enrichment graph){return content(graph,"9223372036854775807");}
    static ReadSharedEnrichmentUseCase.Content content(ReadNeutralEnrichmentUseCase.Enrichment graph,String generation){
        var images=java.util.stream.IntStream.range(0,3).mapToObj(i->new ReadSharedEnrichmentUseCase.Image(new UUID(0x1000000000004000L,0x8000000000000000L+i),1280,1280,i,UNTIL,"synthetic")).toList();
        return new ReadSharedEnrichmentUseCase.Content(PLACE,ROOT,generation,"9223372036854775807","FRESH","PARTIAL","READY",UNTIL,COLLECTED,COLLECTED.plusSeconds(7776000),UNTIL,null,null,images,graph,new ReadNeutralEnrichmentUseCase.Freshness(NOW,graph.citations().stream().map(ReadNeutralEnrichmentUseCase.Citation::id).toList()));
    }
    void response(List<UUID> cards,ReadSharedEnrichmentUseCase.Content content){when(service.query(OWNER,cards)).thenReturn(new SharedSavedPlaceEnrichmentUseCase.Batch(EPOCH,NOW,cards.stream().map(id->new SharedSavedPlaceEnrichmentUseCase.Row(id,content)).toList()));}
    @Test void maximumSummaryAndDetailAreSerializedWithinOuterCapsAndExportedForSharedParser()throws Exception{
        assertThat(ORIGIN.getBytes(StandardCharsets.UTF_8)).hasSize(128);
        var cards=java.util.stream.IntStream.range(0,50).mapToObj(i->new UUID(0x2000000000004000L,0x8000000000000000L+i)).toList();
        var initial=graph(0);int base=JSON.writeValueAsBytes(Map.of("graph",initial,"freshness",Map.of("evaluatedAt",NOW.toString(),"staleCitationIds",initial.citations().stream().map(ReadNeutralEnrichmentUseCase.Citation::id).toList()))).length;
        var maximum=graph(524288-base);assertThat(524288-base).isBetween(0,128*2096);
        response(cards,content(maximum));var summary=query(body(cards,"SUMMARY"));assertThat(summary.getStatusCode().value()).isEqualTo(200);assertThat(summary.getBody().length).isLessThan(110*1024);
        response(List.of(cards.getFirst()),content(maximum));var detail=query(body(List.of(cards.getFirst()),"DETAIL"));assertThat(detail.getStatusCode().value()).isEqualTo(200);assertThat(detail.getBody().length).isLessThan(1048576);
        var envelope=JSON.readTree(detail.getBody()).path("items").get(0).path("enrichment");assertThat(JSON.writeValueAsBytes(Map.of("graph",envelope.path("graph"),"freshness",envelope.path("freshness")))).hasSize(524288);
        var files=new TreeMap<String,byte[]>();files.put("summary50.json",summary.getBody());files.put("detail1.json",detail.getBody());
        UUID requestId=UUID.randomUUID();
        for(String decision:List.of("CACHE_HIT","COOLDOWN","SKIPPED","SCHEDULED","JOINED")){
            when(service.refresh(OWNER,cards.getFirst(),requestId)).thenReturn(new ScheduleSharedEnrichmentUseCase.Receipt(EPOCH,cards.getFirst(),requestId,decision,decision.equals("SKIPPED")?"CAPABILITY_UNAVAILABLE":null,PLACE,ROOT,"9223372036854775807","9223372036854775807",decision.equals("COOLDOWN")?NOW.plusSeconds(60):null));
            var result=execute(controller.refresh(cards.getFirst().toString(),request(JSON.writeValueAsBytes(Map.of("requestId",requestId)),false),auth()));assertThat(result.getStatusCode().value()).isEqualTo(Set.of("JOINED","SCHEDULED").contains(decision)?202:200);files.put("refresh-"+decision+".json",result.getBody());
        }
        Path directory=Path.of("build/shared-enrichment-contract");Files.createDirectories(directory);var hashes=new TreeMap<String,String>();for(var entry:files.entrySet()){Files.write(directory.resolve(entry.getKey()),entry.getValue());hashes.put(entry.getKey(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(entry.getValue())));}
        var process=new ProcessBuilder("git","rev-parse","HEAD").start();String head=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();assertThat(process.waitFor()).isZero();
        Files.write(directory.resolve("manifest.json"),JSON.writeValueAsBytes(Map.of("sourceSha",head,"origin",ORIGIN,"dataEpoch",EPOCH,"cardIds",cards,"requestId",requestId,"files",hashes)));
    }
    @Test void newOptInAddsSummaryAndStructuredDetailsWhileLegacyWireStaysStrict()throws Exception{
        UUID card=UUID.randomUUID();var original=content(graph(0));UUID fact=original.graph().fields().get("PARKING").factIds().getFirst();
        var summaries=Map.of("PARKING",new ReadNeutralEnrichmentUseCase.FieldSummary("식사 시 1시간 무료",original.graph().fields().get("PARKING").factIds()));
        Map<String,List<ReadNeutralEnrichmentUseCase.PracticalDetail>> details=Map.of("PARKING",List.of(new ReadNeutralEnrichmentUseCase.LineDetail(fact,"무료 조건","식사 시 1시간 무료")));
        var current=new ReadSharedEnrichmentUseCase.Content(original.publicPlaceId(),original.incarnationId(),original.generation(),original.publicationRevision(),original.cacheState(),original.textStatus(),original.imageStatus(),original.textDisplayUntil(),original.researchedAt(),original.freshUntil(),original.displayUntil(),original.retryAfter(),original.processingDeadline(),original.images(),original.graph(),original.freshness(),summaries,details);
        response(List.of(card),current);
        var request=request(body(List.of(card),"DETAIL").getBytes(StandardCharsets.UTF_8),false);request.removeHeader("X-PinPop-Enrichment-Contract");request.addHeader("X-PinPop-Enrichment-Contract","shared-place-v2");
        var result=execute(controller.query(request,auth()));assertThat(result.getStatusCode().value()).isEqualTo(200);var envelope=JSON.readTree(result.getBody());
        assertThat(envelope.required("schemaVersion").asString()).isEqualTo("pinpop-shared-place-enrichment.v2");var projection=envelope.required("items").get(0).required("enrichment");
        assertThat(projection.required("schemaVersion").asString()).isEqualTo("pinpop-shared-place-facts.v2");assertThat(projection.required("fieldSummaries").required("PARKING").required("text").asString()).isEqualTo("식사 시 1시간 무료");
        assertThat(projection.required("practicalDetails").required("PARKING").get(0).required("factId").asString()).isEqualTo(fact.toString());assertThat(projection.required("practicalDetails").required("PARKING").get(0).required("label").asString()).isEqualTo("무료 조건");
        var legacy=JSON.readTree(query(body(List.of(card),"DETAIL")).getBody()).required("items").get(0).required("enrichment");assertThat(legacy.has("fieldSummaries")).isFalse();assertThat(legacy.has("practicalDetails")).isFalse();assertThat(legacy.required("graph")).isEqualTo(projection.required("graph"));
    }
    @Test void strictRequestsRejectCountsDuplicatesEnumsUuidsAndExtraKeysBeforeOwnedQuery()throws Exception{
        UUID card=UUID.randomUUID();var cases=List.of(body(List.of(),"SUMMARY"),body(java.util.stream.IntStream.range(0,51).mapToObj(i->UUID.randomUUID()).toList(),"SUMMARY"),body(List.of(card,card),"SUMMARY"),body(List.of(card,UUID.randomUUID()),"DETAIL"),body(List.of(card),"UNKNOWN"),body(List.of(card),"SUMMARY").replace(card.toString(),"invalid"),body(List.of(card),"SUMMARY").replace("\"projection\":","\"extra\":0,\"projection\":"),"{\"cardIds\":[\""+card+"\"],\"projection\":\"SUMMARY\",\"projection\":\"DETAIL\"}");
        for(String value:cases)assertThat(query(value).getStatusCode().value()).as(value).isEqualTo(400);verifyNoInteractions(service);
    }
    @Test void requestAndRefreshStreamingCapsIncludeExactBoundaryAndOneByteOver()throws Exception{
        UUID card=UUID.randomUUID();response(List.of(card),ReadSharedEnrichmentUseCase.Content.absent(PLACE));String query=body(List.of(card),"SUMMARY");UUID requestId=UUID.randomUUID();String refresh=JSON.writeValueAsString(Map.of("requestId",requestId));when(service.refresh(OWNER,card,requestId)).thenReturn(new ScheduleSharedEnrichmentUseCase.Receipt(EPOCH,card,requestId,"SKIPPED","CAPABILITY_UNAVAILABLE",PLACE,null,"0","0",null));
        for(boolean lie:List.of(false,true))for(int delta:List.of(0,1)){
            var q=request((query+" ".repeat(4096+delta-query.length())).getBytes(StandardCharsets.UTF_8),lie);assertThat(execute(controller.query(q,auth())).getStatusCode().value()).isEqualTo(delta==0?200:413);
            var r=request((refresh+" ".repeat(1024+delta-refresh.length())).getBytes(StandardCharsets.UTF_8),lie);assertThat(execute(controller.refresh(card.toString(),r,auth())).getStatusCode().value()).isEqualTo(delta==0?200:413);
        }
    }
    @Test void outboundUtf8GuardAcceptsExactSummaryAndDetailCapsAndRejectsOneByteOver()throws Exception{
        UUID card=UUID.randomUUID();var graph=graph(0);
        // Deliberately invalid service-double revision isolates the outer guard from
        // domain limits. The independently exported maximum valid fixture stays bounded.
        for(String projection:List.of("SUMMARY","DETAIL")){
            int cap=projection.equals("SUMMARY")?131072:1048576;
            response(List.of(card),content(graph,""));int overhead=query(body(List.of(card),projection)).getBody().length;
            for(int delta:List.of(0,1)){
                int bytes=cap+delta-overhead;String filler="가".repeat(bytes/3)+"x".repeat(bytes%3);
                response(List.of(card),content(graph,filler));var result=query(body(List.of(card),projection));
                assertThat(result.getStatusCode().value()).isEqualTo(delta==0?200:503);
                if(delta==0)assertThat(result.getBody()).hasSize(cap);else assertThat(result.getBody().length).isLessThanOrEqualTo(8192);
                assertThat(result.getHeaders().getCacheControl()).contains("no-store");
            }
        }
    }
}
