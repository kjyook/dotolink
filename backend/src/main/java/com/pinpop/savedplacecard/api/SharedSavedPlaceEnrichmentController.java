package com.pinpop.savedplacecard.api;
import com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch;
import com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;
/** Separate exact JSON contract; legacy detail and photo schemas remain unchanged. */
@RestController
@org.springframework.context.annotation.Conditional(SharedSavedPlaceEnrichmentController.Enabled.class)
public final class SharedSavedPlaceEnrichmentController {
    static final class Enabled implements org.springframework.context.annotation.Condition {
        @Override public boolean matches(org.springframework.context.annotation.ConditionContext context,
                org.springframework.core.type.AnnotatedTypeMetadata metadata) {
            return "true".equals(context.getEnvironment().getProperty("pinpop.shared-place-enrichment.enabled", "false"));
        }
    }
    public static final String QUERY="/api/v2/saved-place-card-enrichment/query";
    private final ObjectProvider<SharedSavedPlaceEnrichmentUseCase> services;
    private final ObjectProvider<com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase> imageReaders;
    private final java.util.concurrent.Semaphore streams=new java.util.concurrent.Semaphore(16);
    private final String origin;private final MixedPlaceRequestBodyReader reader=new MixedPlaceRequestBodyReader();
    public SharedSavedPlaceEnrichmentController(ObjectProvider<SharedSavedPlaceEnrichmentUseCase> services,Environment environment,
            ObjectProvider<com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase> imageReaders){
        this.services=services;this.imageReaders=imageReaders;this.origin=environment.getProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN","");
    }
    @GetMapping("/api/v2/saved-place-cards/{cardId}/enrichment/images/{imageId}")
    public void image(@PathVariable String cardId,@PathVariable String imageId,HttpServletRequest request,
            jakarta.servlet.http.HttpServletResponse response,Authentication authentication)throws java.io.IOException{
        try{
            UUID owner=owner(authentication);headers(request);
            if(request.getContentLengthLong()>0||request.getHeader("Transfer-Encoding")!=null||request.getHeader("Range")!=null||request.getInputStream().read()!=-1)throw new Failure(400,"INVALID_REQUEST");
            UUID card=NeutralSavedPlaceHttp.cardUuid(SavedPlaceCardJson.mapper().valueToTree(cardId));
            UUID image=NeutralSavedPlaceHttp.uuid(SavedPlaceCardJson.mapper().valueToTree(imageId));
            if(!streams.tryAcquire())throw new Failure(429,"RATE_LIMITED");
            try{
                var context=request.startAsync();context.setTimeout(5000);
                var transfer=new ImageTransfer(context,request,response,owner,card,image);
                context.addListener(transfer);context.start(transfer);
            }catch(RuntimeException error){streams.release();throw error;}
        }catch(Failure e){writeProblem(request,response,e.status,e.code);if(e.status==429)observe(request,HttpOutcome.Result.BAD);}
        catch(NeutralSavedPlaceHttp.Rejected|IllegalArgumentException e){writeProblem(request,response,400,"INVALID_REQUEST");}
        catch(RuntimeException unavailable){writeProblem(request,response,503,"UNAVAILABLE");}
    }
    private final class ImageTransfer implements Runnable,jakarta.servlet.WriteListener,jakarta.servlet.AsyncListener {
        private final HttpServletRequest request;
        private final jakarta.servlet.AsyncContext context;private final jakarta.servlet.http.HttpServletResponse response;
        private final UUID owner,card,image;private final long end=System.nanoTime()+5_000_000_000L;
        private final java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        private final java.util.concurrent.atomic.AtomicBoolean released=new java.util.concurrent.atomic.AtomicBoolean();
        private volatile boolean reading=true;private byte[] bytes;private int offset;private long deliveryEnd=end;
        ImageTransfer(jakarta.servlet.AsyncContext context,HttpServletRequest request,jakarta.servlet.http.HttpServletResponse response,UUID owner,UUID card,UUID image){this.context=context;this.request=request;this.response=response;this.owner=owner;this.card=card;this.image=image;}
        public void run(){
            try{
                var service=services.getIfAvailable();var objects=imageReaders.getIfAvailable();
                if(service==null||objects==null||!objects.ready())throw new Failure(503,"UNAVAILABLE");
                var grant=service.image(owner,card,image);
                long budget=end-System.nanoTime()-2_000_000_000L;if(budget<=0)throw new Failure(503,"UNAVAILABLE");
                bytes=objects.read(image,grant.version(),java.time.Duration.ofNanos(budget));
                if(System.nanoTime()>=end-2_000_000_000L)throw new Failure(503,"UNAVAILABLE");
                long started=System.nanoTime();var current=service.image(owner,card,image);
                if(!current.dataEpoch().equals(grant.dataEpoch())||!Objects.equals(current.version(),grant.version())||
                    (current.displayUntil()!=null&&!current.evaluatedAt().plusNanos(System.nanoTime()-started).isBefore(current.displayUntil())))throw new Failure(404,"NOT_FOUND");
                if(System.nanoTime()>=end||bytes.length<12||bytes.length>1048576)throw new Failure(503,"UNAVAILABLE");
                if(current.displayUntil()==null)deliveryEnd=end;else{var lifetime=java.time.Duration.between(current.evaluatedAt(),current.displayUntil());var maximum=java.time.Duration.ofNanos(Math.max(0,end-started));deliveryEnd=lifetime.compareTo(maximum)>=0?end:started+lifetime.toNanos();}
                synchronized(this){
                if(closed.get())return;
                observe(request,HttpOutcome.Result.GOOD);response.setStatus(200);response.setContentType("image/webp");response.setContentLength(bytes.length);
                response.setHeader("Cache-Control","private, no-store");response.setHeader("Vary","Authorization, Cookie");response.setHeader("X-Content-Type-Options","nosniff");
                }
            }catch(SharedSavedPlaceEnrichmentUseCase.Rejected denied){prepareProblem(switch(denied.code()){case NOT_FOUND->404;case FORBIDDEN->403;case CONTRACT_RETIRED,DATA_EPOCH_CHANGED->410;case RATE_LIMITED->429;case REQUEST_CONFLICT->409;case UNAVAILABLE->503;},denied.code().name());}
            catch(Failure failure){prepareProblem(failure.status,failure.code);}
            catch(RuntimeException failure){prepareProblem(503,"UNAVAILABLE");}
            finally{reading=false;if(closed.get())release();}
            if(!closed.get())try{response.getOutputStream().setWriteListener(this);}catch(java.io.IOException|RuntimeException failure){observe(request,HttpOutcome.Result.BAD);finish();}
        }
        private synchronized void prepareProblem(int status,String code){if(closed.get())return;var value=problem(status,code);observe(request,((HttpOutcome)value).httpOutcome());bytes=value.getBody();response.setStatus(status);value.getHeaders().forEach((n,v)->response.setHeader(n,String.join(", ",v)));response.setContentLength(bytes.length);}
        public synchronized void onWritePossible()throws java.io.IOException{
            var output=response.getOutputStream();
            while(!closed.get()&&output.isReady()&&offset<bytes.length){
                if(System.nanoTime()>=deliveryEnd){timeout();return;}
                int length=Math.min(16384,bytes.length-offset);output.write(bytes,offset,length);offset+=length;
            }
            if(offset==bytes.length)finish();
        }
        private void release(){if(released.compareAndSet(false,true))streams.release();}
        private void finish(){if(closed.compareAndSet(false,true)){try{context.complete();}finally{if(!reading)release();}}}
        public void onError(Throwable error){observe(request,HttpOutcome.Result.BAD);finish();}
        private synchronized void timeout(){
            if(closed.get())return;
            try{writeProblem(request,response,503,"UNAVAILABLE");}catch(java.io.IOException ignored){}finally{finish();}
        }
        public void onTimeout(jakarta.servlet.AsyncEvent event){timeout();}
        public void onError(jakarta.servlet.AsyncEvent event){observe(request,HttpOutcome.Result.BAD);finish();}
        public void onComplete(jakarta.servlet.AsyncEvent event){closed.set(true);if(!reading)release();}
        public void onStartAsync(jakarta.servlet.AsyncEvent event){}
    }
    private static void writeProblem(HttpServletRequest request,jakarta.servlet.http.HttpServletResponse response,int status,String code)throws java.io.IOException{
        var value=problem(status,code);observe(request,((HttpOutcome)value).httpOutcome());
        if(response.isCommitted())return;
        byte[] body=Objects.requireNonNull(value.getBody());
        response.resetBuffer();response.setStatus(status);value.getHeaders().forEach((name,values)->response.setHeader(name,String.join(", ",values)));
        response.setContentLength(body.length);response.getOutputStream().write(body);
    }
    @PostMapping(QUERY)public WebAsyncTask<ResponseEntity<byte[]>> query(HttpServletRequest request,Authentication authentication){
        return task(()->{
            UUID owner=owner(authentication);boolean summaries=queryHeaders(request);
            long deadline=System.nanoTime()+8_000_000_000L;
            var body=NeutralSavedPlaceHttp.read(request,reader,4096,deadline);NeutralSavedPlaceHttp.exact(body,"cardIds","projection");
            String projection=NeutralSavedPlaceHttp.text(body.get("projection"),7);
            if(!Set.of("SUMMARY","DETAIL").contains(projection))throw NeutralSavedPlaceHttp.invalid();
            var values=body.get("cardIds");if(!values.isArray()||values.isEmpty()||values.size()>("DETAIL".equals(projection)?1:50))throw NeutralSavedPlaceHttp.invalid();
            var ids=new ArrayList<UUID>();for(var value:values)ids.add(NeutralSavedPlaceHttp.cardUuid(value));
            if(new HashSet<>(ids).size()!=ids.size())throw NeutralSavedPlaceHttp.invalid();
            var service=services.getIfAvailable();if(service==null)return problem(503,"UNAVAILABLE");
            var result=service.query(owner,ids);var items=new ArrayList<Map<String,Object>>();
            for(var row:result.items()){
                var c=row.content();var item=new LinkedHashMap<String,Object>();
                item.put("cardId",row.cardId());item.put("publicPlaceId",c.publicPlaceId());item.put("algorithmVersion","shared-place-enrichment.v1");
                item.put("incarnationId",c.incarnationId());item.put("generation",c.generation());item.put("publicationRevision",c.publicationRevision());
                item.put("cacheState",c.cacheState());item.put("textStatus",c.textStatus());item.put("imageStatus",c.imageStatus());
                var validity=new LinkedHashMap<String,Object>();validity.put("displayUntil",time(c.textDisplayUntil()));item.put("textValidity",c.graph()==null?null:validity);
                item.put("researchedAt",time(c.researchedAt()));item.put("freshUntil",time(c.freshUntil()));item.put("displayUntil",time(c.displayUntil()));
                item.put("retryAfter",time(c.retryAfter()));item.put("processingDeadline",time(c.processingDeadline()));
                item.put("images",c.images().stream().map(image->{
                    String url=imageUrl(row.cardId(),image.id());
                    var photo=new LinkedHashMap<String,Object>();photo.put("id",image.id());photo.put("url",url);photo.put("width",image.width());photo.put("height",image.height());photo.put("order",image.order());photo.put("label","장소 사진 "+(image.order()+1));photo.put("displayUntil",time(image.displayUntil()));return photo;
                }).toList());
                if("DETAIL".equals(projection)){
                    if(summaries&&c.graph()!=null){
                        var facts=new LinkedHashMap<String,Object>();facts.put("schemaVersion","pinpop-shared-place-facts.v2");
                        facts.put("graph",graph(c.graph()));facts.put("freshness",Map.of("evaluatedAt",c.freshness().evaluatedAt().toString(),"staleCitationIds",c.freshness().staleCitationIds()));
                        facts.put("fieldSummaries",c.fieldSummaries());facts.put("practicalDetails",c.practicalDetails());item.put("enrichment",facts);
                    }else item.put("enrichment",c.graph()==null?null:Map.of("schemaVersion","pinpop-shared-place-facts.v1",
                        "graph",graph(c.graph()),"freshness",Map.of("evaluatedAt",c.freshness().evaluatedAt().toString(),"staleCitationIds",c.freshness().staleCitationIds())));
                }
                items.add(item);
            }
            var output=Map.of("schemaVersion",summaries?"pinpop-shared-place-enrichment.v2":"pinpop-shared-place-enrichment.v1","dataEpoch",result.dataEpoch(),
                "projection",projection,"evaluatedAt",result.evaluatedAt().toString(),"items",items);
            int cap="DETAIL".equals(projection)?1048576:131072;
            if(summaries&&SavedPlaceCardJson.mapper().writeValueAsBytes(output).length>cap)for(var item:items){
                if(item.get("enrichment") instanceof Map<?,?> facts){
                    var retained=new LinkedHashMap<>(facts);retained.remove("fieldSummaries");retained.remove("practicalDetails");item.put("enrichment",retained);
                }
            }
            return json(200,output,cap);
        });
    }
    @PostMapping("/api/v2/saved-place-cards/{cardId}/enrichment-refresh")
    public WebAsyncTask<ResponseEntity<byte[]>> refresh(@PathVariable String cardId,HttpServletRequest request,Authentication authentication){
        return task(()->{
            UUID owner=owner(authentication);headers(request);
            UUID card=NeutralSavedPlaceHttp.cardUuid(SavedPlaceCardJson.mapper().valueToTree(cardId));
            var body=NeutralSavedPlaceHttp.read(request,reader,1024,System.nanoTime()+8_000_000_000L);NeutralSavedPlaceHttp.exact(body,"requestId");
            UUID requestId=NeutralSavedPlaceHttp.uuid(body.get("requestId"));var service=services.getIfAvailable();
            if(service==null)return problem(503,"UNAVAILABLE");var receipt=service.refresh(owner,card,requestId);
            var value=new LinkedHashMap<String,Object>();value.put("schemaVersion","pinpop-shared-place-refresh.v1");
            value.put("dataEpoch",receipt.dataEpoch());value.put("cardId",receipt.cardId());value.put("requestId",receipt.requestId());
            value.put("decision",receipt.decision());value.put("reason",receipt.reason());value.put("publicPlaceId",receipt.publicPlaceId());
            value.put("incarnationId",receipt.incarnationId());value.put("generation",receipt.generation());value.put("publicationRevision",receipt.publicationRevision());
            value.put("retryAfter",time(receipt.retryAfter()));
            var response = json(Set.of("SCHEDULED","JOINED").contains(receipt.decision())?202:200,value,8192);
            HttpOutcome.Result outcome = switch (receipt.httpResult()) {
                case GOOD -> HttpOutcome.Result.GOOD;
                case BAD -> HttpOutcome.Result.BAD;
                case EXCLUDED -> HttpOutcome.Result.EXCLUDED;
            };
            return HttpOutcomeResponse.of(response, response.getStatusCode().is5xxServerError() ? HttpOutcome.Result.BAD : outcome);
        });
    }
    private static boolean queryHeaders(HttpServletRequest request){
        boolean summaries=Collections.list(request.getHeaders("X-PinPop-Enrichment-Contract")).equals(List.of("shared-place-v2"));
        headers(request,summaries);return summaries;
    }
    static void headers(HttpServletRequest request){headers(request,false);}
    private static void headers(HttpServletRequest request,boolean summaries){
        var place=Collections.list(request.getHeaders("X-PinPop-Place-Contract"));
        var enrichment=Collections.list(request.getHeaders("X-PinPop-Enrichment-Contract"));
        if(place.isEmpty()||enrichment.isEmpty())throw new Failure(409,"CONTRACT_REQUIRED");
        if(place.size()!=1||enrichment.size()!=1||!enrichment.getFirst().equals(summaries?"shared-place-v2":"shared-place-v1"))throw new Failure(400,"INVALID_REQUEST");
        if(place.getFirst().equals("neutral-v1"))throw new Failure(410,"CONTRACT_RETIRED");
        if(!place.getFirst().equals("neutral-v2"))throw new Failure(400,"INVALID_REQUEST");
        if(request.getQueryString()!=null)throw new Failure(400,"INVALID_REQUEST");
    }
    static UUID owner(Authentication auth){
        if(auth==null||!auth.isAuthenticated()||!(auth.getPrincipal() instanceof PlaceImageBatch.Principal principal))throw new Failure(401,"NOT_AUTHENTICATED");
        return principal.userId();
    }
    private String imageUrl(UUID card,UUID image){
        var uri=java.net.URI.create(origin);
        if(!origin.matches("https://[a-z0-9][a-z0-9.-]*")||uri.getHost()==null||origin.getBytes(StandardCharsets.UTF_8).length>128)throw new Failure(503,"UNAVAILABLE");
        String url=origin+"/api/v2/saved-place-cards/"+card+"/enrichment/images/"+image;
        if(url.getBytes(StandardCharsets.UTF_8).length>256)throw new Failure(503,"UNAVAILABLE");return url;
    }
    private static Map<String,Object> graph(ReadNeutralEnrichmentUseCase.Enrichment g){
        var node=new LinkedHashMap<String,Object>();node.put("status",g.status());node.put("policyVersion",g.policyVersion());node.put("researchedAt",time(g.researchedAt()));
        node.put("reason",g.reason());node.put("fields",g.fields());node.put("facts",g.facts());node.put("keywords",g.keywords());node.put("conflicts",g.conflicts());
        node.put("warnings",g.warnings());node.put("description",g.description());node.put("citations",g.citations().stream().map(c->{
            var citation=new LinkedHashMap<String,Object>();citation.put("id",c.id());citation.put("sourceKind",c.sourceKind());citation.put("retrievalMethod",c.retrievalMethod());
            citation.put("sourceOrigin",c.sourceOrigin());citation.put("pageDigest",c.pageDigest());citation.put("observedAt",time(c.observedAt()));citation.put("publishedAt",time(c.publishedAt()));return citation;
        }).toList());return node;
    }
    private static String time(java.time.Instant value){return value==null?null:value.toString();}
    private static WebAsyncTask<ResponseEntity<byte[]>> task(java.util.concurrent.Callable<ResponseEntity<byte[]>> operation){
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(8000L,()->{
            try{return operation.call();}
            catch(Failure e){return problem(e.status,e.code);}
            catch(SharedSavedPlaceEnrichmentUseCase.Rejected e){return problem(switch(e.code()){
                case NOT_FOUND->404;case CONTRACT_RETIRED,DATA_EPOCH_CHANGED->410;case FORBIDDEN->403;case RATE_LIMITED->429;case REQUEST_CONFLICT->409;case UNAVAILABLE->503;},e.code().name());}
            catch(NeutralSavedPlaceHttp.Rejected e){return problem(e.status,e.status==415?"UNSUPPORTED_MEDIA_TYPE":e.status==413?"REQUEST_TOO_LARGE":e.status==503?"UNAVAILABLE":"INVALID_REQUEST");}
            catch(IllegalArgumentException|tools.jackson.core.JacksonException|java.io.IOException e){return problem(400,"INVALID_REQUEST");}
            catch(RuntimeException e){return problem(503,"UNAVAILABLE");}
        });task.onTimeout(()->problem(503,"UNAVAILABLE"));task.onError(()->problem(503,"UNAVAILABLE"));return task;
    }
    static ResponseEntity<byte[]> problem(int status,String code){
        var headers=response(status,"application/problem+json");if(status==429)headers.header("Retry-After","60");
        return HttpOutcomeResponse.of(headers.body(SavedPlaceCardJson.mapper().writeValueAsBytes(Map.of("type","https://pinpop.example/problems/shared-place-enrichment",
            "title","Shared place enrichment request failed","status",status,"code",code,"retryable",status==429||status==503))), switch (code) {
            case "INVALID_REQUEST", "NOT_AUTHENTICATED", "CONTRACT_REQUIRED", "CONTRACT_RETIRED", "DATA_EPOCH_CHANGED",
                "NOT_FOUND", "FORBIDDEN", "REQUEST_CONFLICT", "RATE_LIMITED", "UNSUPPORTED_MEDIA_TYPE", "REQUEST_TOO_LARGE" -> HttpOutcome.Result.EXCLUDED;
            default -> HttpOutcome.Result.BAD;
        });
    }
    private static void observe(HttpServletRequest request, HttpOutcome.Result result) {
        request.setAttribute(HttpOutcome.class.getName(), result);
    }
    private static ResponseEntity<byte[]> json(int status,Object value,int cap){
        byte[] bytes=SavedPlaceCardJson.mapper().writeValueAsBytes(value);return bytes.length>cap?problem(503,"UNAVAILABLE"):response(status,"application/json").body(bytes);
    }
    private static ResponseEntity.BodyBuilder response(int status,String type){return ResponseEntity.status(status).header("Content-Type",type).header("Cache-Control","private, no-store").header("Vary","Authorization, Cookie").header("X-Content-Type-Options","nosniff");}
    static final class Failure extends RuntimeException {final int status;final String code;Failure(int status,String code){super("shared HTTP failure");this.status=status;this.code=code;}}
}
