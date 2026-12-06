package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.http.HttpRequest;
import java.time.*;
import java.util.*;
import java.util.function.IntSupplier;

import com.pinpop.extraction.application.port.out.*;
import com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.pinpop.extractionjob.benchmark.comparison.ComparisonHttpAdmission.Operation.*;
import static com.pinpop.extractionjob.benchmark.comparison.ComparisonFailureTrace.Stage.*;
import static com.pinpop.extractionjob.benchmark.comparison.ComparisonFailureTrace.Reason.*;

/** Request-local remote identities and real acquisition/authorization handoff; no raw output. */
final class ComparisonAcquisitionPolicy implements ComparisonProviderTransports.Policy {
    // Constructed only from the same captured account evidence reviewed by verifyAccount.
    // False/missing facts do not mean free usage. Actor credit usage is booked separately.
    record Billing(Set<String> verifiedZeroAdditionalHttpCharge, boolean actorHardCapVerified,
            boolean actorNoOverageVerified) {
        Billing { verifiedZeroAdditionalHttpCharge = Set.copyOf(verifiedZeroAdditionalHttpCharge); }
    }
    record Input(String url, boolean processingRights, Instant expiresAt) {
        @Override public String toString() { return "PilotInput[redacted]"; }
    }
    private final java.util.concurrent.ConcurrentMap<Integer,Job> jobs=new java.util.concurrent.ConcurrentHashMap<>();
    private final ComparisonEndpointPolicy endpoints;
    private final Billing billing;
    private final BigDecimal actorMaxUsd;
    private final ComparisonJobSignals.Sink sink;
    private final ComparisonHttpAdmission.Grant grants;
    private final IntSupplier activeJob;
    private final List<Input> inputs;
    private final Clock clock;
    private final java.nio.file.Path diagnostics;
    private final ComparisonFailureTrace trace;
    ComparisonAcquisitionPolicy(ComparisonEndpointPolicy endpoints,Billing billing,BigDecimal cap,ComparisonJobSignals.Sink sink,
            ComparisonHttpAdmission.Grant grants,IntSupplier activeJob,List<Input> inputs,Clock clock,java.nio.file.Path diagnostics){
        this(endpoints,billing,cap,sink,grants,activeJob,inputs,clock,diagnostics,null);
    }
    ComparisonAcquisitionPolicy(ComparisonEndpointPolicy endpoints,Billing billing,BigDecimal cap,ComparisonJobSignals.Sink sink,
            ComparisonHttpAdmission.Grant grants,IntSupplier activeJob,List<Input> inputs,Clock clock,java.nio.file.Path diagnostics,ComparisonFailureTrace trace){
        this.endpoints=endpoints;this.billing=billing;this.actorMaxUsd=cap;this.sink=sink;this.grants=grants;
        this.activeJob=activeJob;this.inputs=List.copyOf(inputs);this.clock=clock;this.diagnostics=diagnostics;this.trace=trace;
    }
    private Job current(){Job job=jobs.get(activeJob.getAsInt());if(job==null)throw new IllegalStateException("comparison acquisition not bound");return job;}
    @Override public ComparisonHttpAdmission.Operation authorize(String provider,HttpRequest request)throws IOException{return current().authorize(provider,request);}
    @Override public ComparisonProviderTransports.Facts response(ComparisonHttpAdmission.Operation op,ComparisonHttpAdmission.Lease lease,int status,byte[] body)throws IOException{
        return current().response(op,lease,status,body);
    }
    CaptionAcquisition wrap(CaptionAcquisition original){return new CaptionAcquisition(){
        public CaptionAcquisitionResult acquire(String id,NormalizedInstagramUrl target,Context context){return acquire(id,target,context,CaptionAcquisitionProfile.CAPTION_ONLY_V1);}
        public CaptionAcquisitionResult acquire(String id,NormalizedInstagramUrl target,Context context,CaptionAcquisitionProfile profile){
            int seq=activeJob.getAsInt();Job job=new Job(endpoints,billing,actorMaxUsd,sink,grants,activeJob,inputs,clock,trace,seq);
            if(jobs.putIfAbsent(seq,job)!=null)throw new IllegalStateException("comparison acquisition already bound");
            CaptionAcquisitionResult result;
            try { result=job.wrap(original).acquire(id,target,context,profile); }
            catch(RuntimeException failure){job.failure(ACQUIRE,EXCEPTION,failure);throw failure;}
            try{ComparisonRuntimeObservations.write(diagnostics.resolve("acquisition-"+seq+".json"),Map.of("version",3,"jobSeq",seq,
                "status",result.acquisition().status().name(),"reason",result.acquisition().reasonCode()==null?"NONE":result.acquisition().reasonCode(),
                "cleanup",result.cleanup().status().name(),"cleanupReason",result.cleanup().reasonCode()==null?"NONE":result.cleanup().reasonCode()),false);}
            catch(Exception failure){throw new IllegalStateException("comparison acquisition summary unavailable",failure);}
            return result;
        }
    };}
    AuthorizeDerivedPersistenceUseCase wrap(AuthorizeDerivedPersistenceUseCase original){return new AuthorizeDerivedPersistenceUseCase(){
        public boolean ready(){return original.ready();}
        public com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization authorize(Command command){return current().wrap(original).authorize(command);}
    };}
    private static final class Job implements ComparisonProviderTransports.Policy {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "TIMED-OUT", "ABORTED");
    private final ComparisonEndpointPolicy endpoints;
    private final Billing billing;
    private final BigDecimal actorMaxUsd;
    private final ComparisonJobSignals.Sink sink;
    private final ComparisonHttpAdmission.Grant grants;
    private final IntSupplier activeJob;
    private final List<Input> inputs;
    private final Clock clock;
    private final ComparisonFailureTrace trace;
    private final int diagnosticJob;
    private ComparisonHttpAdmission.Operation lastOperation;
    private Integer lastStatus;
    private int job = -1;
    private long began;
    private boolean acquisitionComplete, acquisitionSent, createRequested, terminal, capValid, actorSettled, downstreamAllowed;
    private String hold;
    private ComparisonEndpointPolicy.RunTargets run;
    private CaptionAcquisitionResult acquired;

    Job(ComparisonEndpointPolicy endpoints, Billing billing, BigDecimal actorMaxUsd,
            ComparisonJobSignals.Sink sink, ComparisonHttpAdmission.Grant grants,
            IntSupplier activeJob, List<Input> inputs, Clock clock, ComparisonFailureTrace trace,int diagnosticJob) {
        this.endpoints = endpoints; this.billing = billing; this.actorMaxUsd = actorMaxUsd;
        this.sink = sink; this.grants = grants; this.activeJob = activeJob;
        this.inputs = List.copyOf(inputs); this.clock = clock; this.trace=trace;this.diagnosticJob=diagnosticJob;
    }

    private synchronized void begin(NormalizedInstagramUrl target, CaptionAcquisitionProfile profile) {
        int current = activeJob.getAsInt();
        require(current >= 0 && current < inputs.size() && current != job && (job < 0 || acquisitionComplete), JOB_BINDING);
        Input input = inputs.get(current);
        require(profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1
                && input.processingRights() && clock.instant().isBefore(input.expiresAt())
                && input.url().equals(target.normalizedUrl()), INPUT_BINDING);
        job = current; began = System.nanoTime(); acquisitionComplete = false; acquisitionSent = false; createRequested = false;
        terminal = false; capValid = true; actorSettled = false; downstreamAllowed = false;
        hold = null; run = null; acquired = null;
    }

    @Override public synchronized ComparisonHttpAdmission.Operation authorize(String provider, HttpRequest request) throws IOException {
        if (job != activeJob.getAsInt()) throw denied(AUTHORIZE,JOB_BINDING);
        ComparisonHttpAdmission.Operation operation;
        try { operation = endpoints.classify(provider, request, run); }
        catch(IOException|RuntimeException failure){failure(AUTHORIZE,EXCEPTION,failure);throw failure;}
        lastOperation=operation;lastStatus=null;step(AUTHORIZE);
        if (operation == CREATE) {
            if (createRequested || acquisitionComplete) throw denied(AUTHORIZE,DUPLICATE_CREATE);
            createRequested = true;
        } else if (!provider.equals("apify") && !downstreamAllowed) throw denied(AUTHORIZE,DOWNSTREAM_NOT_ALLOWED);
        return operation;
    }

    @Override public synchronized ComparisonProviderTransports.Facts response(ComparisonHttpAdmission.Operation operation,
            ComparisonHttpAdmission.Lease lease, int status, byte[] body) throws IOException {
        if (job != activeJob.getAsInt()) throw denied(RESPONSE,JOB_BINDING);
        lastOperation=operation;lastStatus=status;step(RESPONSE);
        Long charge = billing.verifiedZeroAdditionalHttpCharge().contains(operation.provider) ? Long.valueOf(0)
                : operation == GENERATE ? ComparisonGeminiBilling.charge(status, body) : null;
        String remote = null;
        if (operation == CREATE) {
            hold = lease.holdId();
            // A server error/redirect is not positive evidence that no Actor started.
            remote = Set.of(400, 401, 403, 404, 422, 429).contains(status) ? "not-started" : "unknown";
        }
        if (operation.provider.equals("apify") && status >= 200 && status < 300
                && Set.of(CREATE, OBSERVE, ABORT, CLEANUP_OBSERVE).contains(operation)) {
            try {
                JsonNode data = JSON.readTree(body).path("data");
                String id = id(data.path("id"));
                if (id != null && (operation == CREATE || run != null && run.run().equals(id))) {
                    var old = run;
                    run = new ComparisonEndpointPolicy.RunTargets(id,
                            retained(data.path("defaultDatasetId"), old == null ? null : old.dataset()),
                            retained(data.path("defaultKeyValueStoreId"), old == null ? null : old.store()),
                            retained(data.path("defaultRequestQueueId"), old == null ? null : old.queue()));
                    if (operation == CREATE) remote = "started";
                    terminal |= TERMINAL.contains(data.path("status").asText());
                    JsonNode cap = data.path("options").path("maxTotalChargeUsd");
                    capValid &= cap.isNumber() && cap.decimalValue().signum() >= 0
                            && cap.decimalValue().compareTo(actorMaxUsd) <= 0;
                }
            } catch (RuntimeException malformed) {
                // Leave cleanup to the production parser/client; never discard its addressable run.
                capValid = false;
            }
        }
        Long units=0L,inputTokens=null,outputTokens=null;
        if(operation==TAVILY_EXTRACT){units=null;try{var used=JSON.readTree(body).path("usage").path("credits");
            if(status>=200&&status<300&&used.isNumber()&&used.decimalValue().signum()>=0)
                units=used.decimalValue().movePointRight(6).longValueExact();
        }catch(RuntimeException invalid){units=null;}}
        if(operation==GENERATE&&status==200&&ComparisonGeminiBilling.charge(status,body)!=null){
            var used=JSON.readTree(body).path("usageMetadata");inputTokens=used.path("promptTokenCount").asLong();
            outputTokens=used.path("candidatesTokenCount").asLong()+used.path("thoughtsTokenCount").asLong(0);
        }
        return new ComparisonProviderTransports.Facts(charge, remote,units,inputTokens,outputTokens);
    }

    CaptionAcquisition wrap(CaptionAcquisition delegate) {
        return new CaptionAcquisition() {
            @Override public CaptionAcquisitionResult acquire(String requestId, NormalizedInstagramUrl target, Context context) {
                return acquire(requestId, target, context, CaptionAcquisitionProfile.CAPTION_ONLY_V1);
            }
            @Override public CaptionAcquisitionResult acquire(String requestId, NormalizedInstagramUrl target, Context context,
                    CaptionAcquisitionProfile profile) {
                begin(target, profile);
                CaptionAcquisitionResult result = delegate.acquire(requestId, target, context, profile);
                finish(result); return result;
            }
        };
    }

    private synchronized void finish(CaptionAcquisitionResult result) {
        require(job == activeJob.getAsInt() && !acquisitionComplete, FINISH_BINDING);
        acquired = result; acquisitionComplete = true;
        boolean cleaned = result.cleanup().status() == CleanupStatus.SUCCEEDED;
        try {
            if (run != null) {
                boolean bounded = capValid && billing.actorHardCapVerified() && billing.actorNoOverageVerified();
                var facts = new LinkedHashMap<String, Object>();
                facts.put("jobSeq", job); facts.put("holdId", hold); facts.put("terminal", terminal);
                facts.put("cleaned", cleaned); facts.put("costMicrousd", null); facts.put("chargedMicrousd", null);
                facts.put("upperBoundVerified", bounded); step(ACTOR_SETTLE);sink.send("ACTOR_SETTLE", facts);
                actorSettled = terminal && cleaned && bounded;
            }
            // Failed/empty/truncated acquisition returns before the product's derived authorization port.
            // A missing public discriminator is unknown, not a newly invented public or denied result.
            if (!completeCaption(result)) acquisition(false);
            else require(actorSettled, ACTOR_NOT_SETTLED);
        } catch (IOException failure) { failure(ACTOR_SETTLE,EXCEPTION,failure);throw new UncheckedIOException(failure); }
    }

    AuthorizeDerivedPersistenceUseCase wrap(AuthorizeDerivedPersistenceUseCase delegate) {
        return new AuthorizeDerivedPersistenceUseCase() {
            @Override public boolean ready() { return delegate.ready(); }
            @Override public com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization authorize(Command command) {
                com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization decision;
                try { decision = delegate.authorize(command); }
                catch(RuntimeException failure){failure(AUTHORIZE,EXCEPTION,failure);throw failure;}
                synchronized (Job.this) {
                    require(job == activeJob.getAsInt() && acquisitionComplete && completeCaption(acquired)
                            && command.target().normalizedUrl().equals(inputs.get(job).url())
                            && actorSettled && !downstreamAllowed
                            && JSON.valueToTree(command.acquisition().document()).equals(JSON.valueToTree(acquired.document()))
                            && JSON.valueToTree(command.acquisition().access()).equals(JSON.valueToTree(acquired.access()))
                            && JSON.valueToTree(command.acquisition().acquisition()).equals(JSON.valueToTree(acquired.acquisition()))
                            && JSON.valueToTree(command.acquisition().cleanup()).equals(JSON.valueToTree(acquired.cleanup())), DERIVED_BINDING);
                    boolean allowed = decision.decision() == com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization
                            .Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED;
                    try { acquisition(allowed); } catch (IOException failure) { failure(ACQUISITION_SETTLE,EXCEPTION,failure);throw new UncheckedIOException(failure); }
                    require(!allowed || downstreamAllowed, ACQUISITION_GRANT);
                }
                return decision; // The same production authorization, before any cache read/fill.
            }
        };
    }

    private void acquisition(boolean cacheAllowed) throws IOException {
        require(!acquisitionSent, DUPLICATE_ACQUISITION); acquisitionSent = true;
        Boolean currentPublic = acquired.document() != null
                && acquired.access().decision() == AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW ? Boolean.TRUE : null;
        boolean cleaned = acquired.cleanup().status() == CleanupStatus.SUCCEEDED;
        boolean rights = inputs.get(job).processingRights() && clock.instant().isBefore(inputs.get(job).expiresAt());
        var facts = new LinkedHashMap<String, Object>();
        facts.put("jobSeq", job); facts.put("public", currentPublic); facts.put("rights", rights);
        facts.put("cleaned", cleaned); facts.put("cacheRights", cacheAllowed);
        step(ACQUISITION_SETTLE);
        if (currentPublic == null || !cleaned || !actorSettled) {
            sink.send("ACQUISITION_SETTLE", facts); return;
        }
        long remaining = Duration.ofSeconds(120).toNanos() - (System.nanoTime() - began);
        if (remaining <= 0) throw denied(ACQUISITION_SETTLE,ACQUISITION_DEADLINE);
        try {
            JsonNode grant = grants.request("ACQUISITION_SETTLE", facts, "acquisition/" + job,
                    Duration.ofNanos(remaining), false);
            boolean expected = currentPublic && rights && cacheAllowed;
            if (!grant.path("allowed").isBoolean() || grant.path("allowed").asBoolean() != expected) throw denied(ACQUISITION_SETTLE,ACQUISITION_GRANT);
            downstreamAllowed = expected;
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt();failure(ACQUISITION_SETTLE,INTERRUPTED,interrupted);throw new IOException("pilot acquisition interrupted",interrupted); }
    }

    private static boolean completeCaption(CaptionAcquisitionResult result) {
        return result != null && result.readyForExtraction() && result.document().caption().status() == CaptionStatus.COLLECTED;
    }
    private static String id(JsonNode value) {
        return value.isString() && value.asText().matches("[A-Za-z0-9_-]{1,64}") ? value.asText() : null;
    }
    private static String retained(JsonNode value, String previous) { String next = id(value); return next == null ? previous : next; }
    private IOException denied(ComparisonFailureTrace.Stage stage,ComparisonFailureTrace.Reason reason) {
        var failure=new IOException("pilot acquisition evidence unconfirmed");failure(stage,reason,failure);return failure;
    }
    private void require(boolean value,ComparisonFailureTrace.Reason reason) {
        if(!value)throw new UncheckedIOException(denied(ACQUIRE,reason));
    }
    private void step(ComparisonFailureTrace.Stage stage){
        try{if(trace!=null)trace.step(stage,diagnosticJob,lastOperation,lastStatus);}catch(RuntimeException unavailable){ }
    }
    private synchronized void failure(ComparisonFailureTrace.Stage stage,ComparisonFailureTrace.Reason reason,Throwable failure){
        try{if(trace!=null)trace.failure(stage,reason,diagnosticJob,lastOperation,lastStatus,failure,
                Map.of("runKnown",run!=null,"terminal",terminal,"capValid",capValid,"actorSettled",actorSettled,
                    "acquisitionComplete",acquisitionComplete,"acquisitionSent",acquisitionSent,
                    "cleanupSucceeded",acquired!=null&&acquired.cleanup().status()==CleanupStatus.SUCCEEDED,
                    "downstreamAllowed",downstreamAllowed));}catch(RuntimeException unavailable){ }
    }
    @Override public String toString() { return "ComparisonAcquisitionPolicy[redacted]"; }
    }
}
