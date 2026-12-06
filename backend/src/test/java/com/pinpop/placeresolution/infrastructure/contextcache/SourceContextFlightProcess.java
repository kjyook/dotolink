package com.pinpop.placeresolution.infrastructure.contextcache;

import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.contextcache.*;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.bootstrap.*;
import com.pinpop.placeresolution.infrastructure.context.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Independent disposable JVM and loopback providers; never reads developer env/provider keys. */
public final class SourceContextFlightProcess {
    static final String CAPTION="성수 카페";
    static final String RESPONSE="""
        {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
        "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},"sharedPlaceClaims":[],"nonCandidateMentions":[],
        "places":[{"placeName":{"value":"카페","evidenceQuote":"카페"},"branchHint":{"value":null,"evidenceQuote":null},"regionHint":{"value":null,"evidenceQuote":null},
        "addressHint":{"value":null,"evidenceQuote":null},"contextHint":{"value":null,"evidenceQuote":null},"entryEvidenceQuote":null,
        "attribution":{"status":"NOT_STATED_FOR_PLACE","ambiguousEvidenceQuotes":[]},"summary":{"value":null,"evidenceQuotes":[]},
        "keywords":[],"mentionedItems":[],"businessHours":[]}]}
        """;
    static String response(boolean quality) {
        return quality ? RESPONSE : RESPONSE.replace("\"nonCandidateMentions\":[],", "").replace("\"entryEvidenceQuote\":null,", "");
    }
    static SourceContextExtractionResult mapped(String caption,boolean quality) {
        return quality ? new SourceContextMapperV3().validate(response(quality),caption,new SourceContextProfileV3().extraction())
                : new SourceContextMapperV2().validate(response(quality),caption,new SourceContextProfileV2().extraction());
    }
    static AdmissionLease lease() { return new AdmissionLease() {
        public ProviderRoute route(){return ProviderRoute.PLACE_RESOLUTION;} public boolean isActive(){return true;}
        public boolean isCancellationRequested(){return false;} public void close(){ }
    }; }
    static void requireTargets(String jdbc,String endpoint) {
        if(!jdbc.matches("jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1):[0-9]{1,5}/pinpop(?:\\?loggerLevel=OFF)?"))
            throw new IllegalArgumentException("disposable loopback JDBC target required");
        var uri=URI.create(endpoint);
        if(!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || uri.getPort()<1
                || uri.getUserInfo()!=null || uri.getRawQuery()!=null || uri.getFragment()!=null || !uri.getPath().isEmpty())
            throw new IllegalArgumentException("loopback provider target required");
    }
    // Native process arguments can be ASCII on Linux despite Java's UTF-8 default.
    // Transport closed fixture caption bytes as ASCII, then decode explicitly.
    static String decodeCaption(String encoded) {
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(Base64.getDecoder().decode(encoded))).toString();
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException invalid) {
            throw new IllegalArgumentException("invalid fixture caption encoding");
        }
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=6) throw new IllegalArgumentException("six closed fixture arguments required");
        String url=args[0],base=args[1],mode=args[2],caption=decodeCaption(args[3]); boolean enabled=Boolean.parseBoolean(args[4]);
        requireTargets(url,base);
        long wait=Long.parseLong(args[5]); boolean quality=mode.equals("quality");
        var ds=new DriverManagerDataSource(url,"pinpop_auth_runtime","w4-test-runtime");
        var http=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        java.util.function.Function<String,String> post=path->{
            try { return http.send(HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(3))
                    .POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString()).body(); }
            catch(Exception failure){throw new IllegalStateException("loopback unavailable");}
        };
        // Every independent request freshly acquires, cleans and authorizes before a V5 MISS.
        post.apply("/acquire");post.apply("/cleanup");post.apply("/rights");
        var modelSession=new ModelInferenceSession(){ };
        RunStructuredPromptUseCase useCase=command->{
            String response=post.apply("/gemini");
            if(mode.equals("exception")) throw new IllegalStateException("bounded transport unavailable");
            ModelInvocationOutcome outcome=mode.equals("cancel-zero")?ModelInvocationOutcome.CANCELLED:ModelInvocationOutcome.SUCCEEDED;
            var observation=new ModelInvocationObservation(command.profile().profileId(),command.profile().profileVersion(),command.profile().modelId(),
                    "sha256:"+"1".repeat(64),"sha256:"+"2".repeat(64),outcome==ModelInvocationOutcome.SUCCEEDED?1:0,
                    ModelInvocationLatencyBucket.LT_5_S,outcome,null,null,null,null,null);
            return outcome==ModelInvocationOutcome.SUCCEEDED ? new RunStructuredPromptResult.Succeeded(quality ? response : response(false),observation)
                    : new RunStructuredPromptResult.Failed(ModelInferenceFailureReason.CANCELLED,null,true,observation);
        };
        SourceContextExtraction extraction=quality?new ModelInferenceSourceEntryBridge(useCase):new ModelInferenceCollectionContextBridge(useCase);
        var digests=mapped(caption,quality).digests();var key=new SourceContextCacheKey(digests.sourceContentSha256(),digests.extractionContractSha256());
        long started=System.nanoTime(),end=started+Duration.ofSeconds(8).toNanos();
        try(var cache=new JdbcSourceContextCacheAdapter(ds);var flights=new JdbcSourceContextCacheFlightsAdapter(ds,cache)) {
            var before=cache.find(key,caption,5_000);
            SourceContextCacheResult result=before;
            if(before instanceof SourceContextCacheResult.NotFound) result=new SourceContextCacheFlightService(cache,flights,enabled,wait,Clock.systemUTC())
                    .resolve(key,new CollectionContextExtractionCommand("flight-child",caption,new ModelInferenceContext(modelSession),Duration.ofSeconds(8),()->false,lease()),
                        extraction,()->Math.max(0,(end-System.nanoTime())/1_000_000L),()->System.nanoTime()>=end).cache();
            if(result instanceof SourceContextCacheResult.Found found && found.record().snapshot().placeContexts().size()==1) {
                post.apply("/kakao");post.apply("/proof");
                System.out.println("VALID|"+(System.nanoTime()-started)/1_000_000L);System.exit(0);
            }
            System.out.println("FAILED|"+(System.nanoTime()-started)/1_000_000L);System.exit(2);
        }
    }
}
