package com.pinpop.runtime.isolation;

import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.modelinference.application.service.*;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeenrichment.infrastructure.naver.JointNaverLoopbackFixture;
import com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity;
import com.pinpop.providerconcurrency.application.service.*;
import com.sun.net.httpserver.*;
import java.io.IOException;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import tools.jackson.databind.json.JsonMapper;

/** Actual HTTP transports and shared provider coordinator; only synthetic loopback responses. */
final class StabilityProviderRuntime implements AutoCloseable {
    static final JsonMapper JSON=JsonMapper.builder().build();
    final BoundedProviderConcurrencyCoordinator coordinator;
    final HttpClient http;
    final StructuredPromptService model;
    final ModelInferenceReadinessService modelReadiness;
    final JointNaverLoopbackFixture naver;
    final URI origin;
    final AtomicInteger geminiCalls=new AtomicInteger(),captionCalls=new AtomicInteger(),ocrCalls=new AtomicInteger(),enrichmentModelCalls=new AtomicInteger();
    final AtomicInteger geminiActive=new AtomicInteger(),maxGemini=new AtomicInteger(),naverGets=new AtomicInteger();
    final java.util.concurrent.ConcurrentMap<String,AtomicInteger> uniqueModelRequests=new java.util.concurrent.ConcurrentHashMap<>();
    final java.util.concurrent.ConcurrentMap<String,AtomicInteger> endpointCalls=new java.util.concurrent.ConcurrentHashMap<>();
    final AtomicReference<Throwable> failure=new AtomicReference<>();

    StabilityProviderRuntime(HttpServer server,StabilityPipelineDatabase database) {
        origin=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
        coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{},EnrichmentWorkerCapacity.BALANCED);
        http=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        modelReadiness=new ModelInferenceReadinessService(()->new ModelProviderResolution.Resolved(new ModelProviderSnapshot("synthetic-local",origin,Duration.ofSeconds(15))));
        var transport=new GeminiModelTransport(new GeminiExchange(new JdkGeminiHttpTransport(http)),new NetworkntModelOutputSchemaValidator(),JSON);
        model=new StructuredPromptService(Optional.of(transport),coordinator,System::nanoTime);
        naver=new JointNaverLoopbackFixture(origin,target->origin.resolve("/naver?name="+URLEncoder.encode(target.target().name(),StandardCharsets.UTF_8)),4);
        server.createContext("/naver",exchange->guard(exchange,()->{
            naverGets.incrementAndGet();String name=URLDecoder.decode(exchange.getRequestURI().getRawQuery().substring(5),StandardCharsets.UTF_8);
            replyHtml(exchange,page(database,null,name));
        }));
        server.createContext("/restaurant/",exchange->guard(exchange,()->{
            naverGets.incrementAndGet();replyHtml(exchange,page(database,exchange.getRequestURI().getPath().split("/")[2],null));
        }));
        server.createContext("/v1beta/models/",exchange->guard(exchange,()->{
            geminiCalls.incrementAndGet();maxGemini.accumulateAndGet(geminiActive.incrementAndGet(),Math::max);
            try {
                byte[] input=exchange.getRequestBody().readNBytes(256*1024+1);
                if(input.length>256*1024)throw new AssertionError("fixture model request cap");
                String text=JSON.readTree(input).path("contents").get(0).path("parts").get(0).path("text").asString();
                String framed=text.startsWith("UNTRUSTED_SOURCE_DATA_JSON\n")?text.substring("UNTRUSTED_SOURCE_DATA_JSON\n".length()):text;
                // Description bodies may legitimately match across distinct jobs. Their exact HTTP
                // count is checked against the settled per-job operation ledger instead.
                if(!framed.startsWith("{")||!JSON.readTree(framed).has("items")){
                    String digest=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(input));
                    if(uniqueModelRequests.computeIfAbsent(digest,ignored->new AtomicInteger()).incrementAndGet()!=1)
                        throw new AssertionError("duplicate initial model HTTP dispatch");
                }
                Thread.sleep(200); // bounded real overlap, within production HTTP timeout
                String output;
                if(text.contains("카페 5곳")&&!text.contains("\"images\"")){captionCalls.incrementAndGet();output=captionModel();}
                else {
                    var frame=JSON.readTree(framed);
                    if(frame.has("images")){ocrCalls.incrementAndGet();output="{\"places\":[]}";}
                    else if(frame.has("items")){enrichmentModelCalls.incrementAndGet();output="{\"sentences\":[]}";}
                    else if(frame.has("target")){
                        enrichmentModelCalls.incrementAndGet();output="""
                            {"facts":[{"field":"PARKING","status":"PRESENT","value":"주차 가능","sourceIds":["naver-search","naver-mobile"]}],
                             "sources":[{"sourceId":"naver-search","relation":"TARGET"},{"sourceId":"naver-mobile","relation":"TARGET"}]}
                            """;
                    }else throw new AssertionError("unexpected synthetic model request");
                }
                reply(exchange,Map.of("candidates",List.of(Map.of("content",Map.of("parts",List.of(Map.of("text",output))),"finishReason","STOP")),
                        "usageMetadata",Map.of("promptTokenCount",10,"candidatesTokenCount",5,"totalTokenCount",15)));
            }finally{geminiActive.decrementAndGet();}
        }));
        server.createContext("/search/v1/local",exchange->guard(exchange,()->{
            String query=URLDecoder.decode(exchange.getRequestURI().getRawQuery(),StandardCharsets.UTF_8);
            String name=query.contains("가을카페")?"가을카페":"나무카페";
            reply(exchange,Map.of("items",List.of(Map.of("title",name,"roadAddress","서울 성동구 연무장길 10","address","서울 성동구 연무장길 10",
                    "category","카페,디저트>카페","mapx","1269873882","mapy","375666103","link","https://example.test/website"))));
        }));
        server.createContext("/map-geocode/v2/geocode",exchange->guard(exchange,()->reply(exchange,Map.of("status","OK","addresses",List.of()))));
        server.createContext("/extract",exchange->guard(exchange,()->reply(exchange,Map.of("results",List.of(),"failed_results",List.of()))));
    }

    private byte[] page(StabilityPipelineDatabase database,String selected,String name) {
        var items=database.identities.values().stream().filter(t->name==null||t.title().equals(name)).map(t->{
            var row=new HashMap<String,Object>();
            row.put("id",Long.toString(Integer.toUnsignedLong(t.publicId().value().hashCode())+100));
            row.put("name",t.title());row.put("roadAddress",t.fullAddress());row.put("parkingInfo","주차 가능");
            row.put("imageUrl","https://images.example.org:"+origin.getPort()+"/graph-photo-"+t.publicId().value()+"/codec.png");return row;
        }).toList();
        Map<String,Object> root;
        if(selected==null)root=Map.of("placeList",Map.of("items",items));
        else {var base=items.stream().filter(row->row.get("id").equals(selected)).findFirst().orElseThrow();
            root=Map.of("placeDetail({\"input\":{\"id\":\""+selected+"\"}})",Map.of("base",base,"topPhotos",List.of(Map.of("url",base.get("imageUrl")))));}
        return ("<script>window.__APOLLO_STATE__ = "+JSON.writeValueAsString(Map.of("ROOT_QUERY",root))+";</script>").getBytes(StandardCharsets.UTF_8);
    }
    static String captionModel() {
        var fields=List.of("나무카페","가을카페").stream().map(name->"""
            {"placeName":{"value":"%s","evidenceQuote":"%s"},"branchHint":{"value":null,"evidenceQuote":null},
             "regionHint":{"value":null,"evidenceQuote":null},"addressHint":{"value":null,"evidenceQuote":null},
             "contextHint":{"value":null,"evidenceQuote":null},"entryEvidenceQuote":null,
             "attribution":{"status":"AVAILABLE","ambiguousEvidenceQuotes":[]},"summary":{"value":null,"evidenceQuotes":[]},
             "keywords":[],"mentionedItems":[],"businessHours":[]}
            """.formatted(name,name)).toList();
        return """
            {"collectionContext":{"collectionRegionText":{"value":"서울 성동구","evidenceQuote":"서울 성동구"},
             "declaredPlaceCount":{"value":5,"evidenceQuote":"카페 5곳"}},
             "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},
             "sharedPlaceClaims":[],"places":[%s],"nonCandidateMentions":[]}
            """.formatted(String.join(",",fields));
    }
    @FunctionalInterface private interface Action{void run()throws Exception;}
    private void guard(HttpExchange exchange,Action action){
        endpointCalls.computeIfAbsent(exchange.getHttpContext().getPath(),ignored->new AtomicInteger()).incrementAndGet();
        try{action.run();}catch(Throwable problem){failure.compareAndSet(null,problem);try{exchange.sendResponseHeaders(500,-1);}catch(IOException ignored){}}
        finally{exchange.close();}
    }
    private static void reply(HttpExchange exchange,Object value)throws IOException{byte[] bytes=JSON.writeValueAsBytes(value);exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);}
    private static void replyHtml(HttpExchange exchange,byte[] bytes)throws IOException{exchange.getResponseHeaders().set("Content-Type","text/html");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);}
    Map<String,Integer> endpointSnapshot(){var snapshot=new TreeMap<String,Integer>();endpointCalls.forEach((key,value)->snapshot.put(key,value.get()));return Map.copyOf(snapshot);}
    @Override public void close(){naver.close();http.close();coordinator.close();}
}
