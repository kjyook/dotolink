package com.pinpop.extractionjob.benchmark;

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

import static com.pinpop.extractionjob.benchmark.PaidPilotHttpAdmission.Operation.*;

/** Request-local remote identities and real acquisition/authorization handoff; no raw output. */
final class PaidPilotAcquisitionPolicy implements PaidPilotProviderTransports.Policy {
    // Constructed only from the same captured account evidence reviewed by verifyAccount.
    // False/missing facts do not mean free usage. Actor credit usage is booked separately.
    record Billing(Set<String> verifiedZeroAdditionalHttpCharge, boolean actorHardCapVerified,
            boolean actorNoOverageVerified) {
        Billing { verifiedZeroAdditionalHttpCharge = Set.copyOf(verifiedZeroAdditionalHttpCharge); }
    }
    record Input(String url, boolean processingRights, Instant expiresAt) {
        @Override public String toString() { return "PilotInput[redacted]"; }
    }
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "TIMED-OUT", "ABORTED");
    private final PaidPilotEndpointPolicy endpoints;
    private final Billing billing;
    private final BigDecimal actorMaxUsd;
    private final PaidPilotJobSignals.Sink sink;
    private final PaidPilotHttpAdmission.Grant grants;
    private final IntSupplier activeJob;
    private final List<Input> inputs;
    private final Clock clock;
    private int job = -1;
    private long began;
    private boolean acquisitionComplete, acquisitionSent, createRequested, terminal, capValid, actorSettled, downstreamAllowed;
    private String hold;
    private PaidPilotEndpointPolicy.RunTargets run;
    private CaptionAcquisitionResult acquired;

    PaidPilotAcquisitionPolicy(PaidPilotEndpointPolicy endpoints, Billing billing, BigDecimal actorMaxUsd,
            PaidPilotJobSignals.Sink sink, PaidPilotHttpAdmission.Grant grants,
            IntSupplier activeJob, List<Input> inputs, Clock clock) {
        this.endpoints = endpoints; this.billing = billing; this.actorMaxUsd = actorMaxUsd;
        this.sink = sink; this.grants = grants; this.activeJob = activeJob;
        this.inputs = List.copyOf(inputs); this.clock = clock;
    }

    private synchronized void begin(NormalizedInstagramUrl target, CaptionAcquisitionProfile profile) {
        int current = activeJob.getAsInt();
        require(current >= 0 && current < inputs.size() && current != job && (job < 0 || acquisitionComplete));
        Input input = inputs.get(current);
        require(profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1
                && input.processingRights() && clock.instant().isBefore(input.expiresAt())
                && input.url().equals(target.normalizedUrl()));
        job = current; began = System.nanoTime(); acquisitionComplete = false; acquisitionSent = false; createRequested = false;
        terminal = false; capValid = true; actorSettled = false; downstreamAllowed = false;
        hold = null; run = null; acquired = null;
    }

    @Override public synchronized PaidPilotHttpAdmission.Operation authorize(String provider, HttpRequest request) throws IOException {
        if (job != activeJob.getAsInt()) throw denied();
        var operation = endpoints.classify(provider, request, run);
        if (operation == CREATE) {
            if (createRequested || acquisitionComplete) throw denied();
            createRequested = true;
        } else if (!provider.equals("apify") && !downstreamAllowed) throw denied();
        return operation;
    }

    @Override public synchronized PaidPilotProviderTransports.Facts response(PaidPilotHttpAdmission.Operation operation,
            PaidPilotHttpAdmission.Lease lease, int status, byte[] body) throws IOException {
        if (job != activeJob.getAsInt()) throw denied();
        Long charge = billing.verifiedZeroAdditionalHttpCharge().contains(operation.provider) ? 0L
                : operation == GENERATE ? PaidPilotGeminiBilling.charge(status, body) : null;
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
                    run = new PaidPilotEndpointPolicy.RunTargets(id,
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
        return new PaidPilotProviderTransports.Facts(charge, remote);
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
        require(job == activeJob.getAsInt() && !acquisitionComplete);
        acquired = result; acquisitionComplete = true;
        boolean cleaned = result.cleanup().status() == CleanupStatus.SUCCEEDED;
        try {
            if (run != null) {
                boolean bounded = capValid && billing.actorHardCapVerified() && billing.actorNoOverageVerified();
                var facts = new LinkedHashMap<String, Object>();
                facts.put("jobSeq", job); facts.put("holdId", hold); facts.put("terminal", terminal);
                facts.put("cleaned", cleaned); facts.put("costMicrousd", null); facts.put("chargedMicrousd", null);
                facts.put("upperBoundVerified", bounded); sink.send("ACTOR_SETTLE", facts);
                actorSettled = terminal && cleaned && bounded;
            }
            // Failed/empty/truncated acquisition returns before the product's derived authorization port.
            // A missing public discriminator is unknown, not a newly invented public or denied result.
            if (!completeCaption(result)) acquisition(false);
            else require(actorSettled);
        } catch (IOException failure) { throw unchecked(); }
    }

    AuthorizeDerivedPersistenceUseCase wrap(AuthorizeDerivedPersistenceUseCase delegate) {
        return new AuthorizeDerivedPersistenceUseCase() {
            @Override public boolean ready() { return delegate.ready(); }
            @Override public com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization authorize(Command command) {
                var decision = delegate.authorize(command);
                synchronized (PaidPilotAcquisitionPolicy.this) {
                    require(job == activeJob.getAsInt() && acquisitionComplete && completeCaption(acquired)
                            && command.target().normalizedUrl().equals(inputs.get(job).url())
                            && actorSettled && !downstreamAllowed
                            && JSON.valueToTree(command.acquisition().document()).equals(JSON.valueToTree(acquired.document()))
                            && JSON.valueToTree(command.acquisition().access()).equals(JSON.valueToTree(acquired.access()))
                            && JSON.valueToTree(command.acquisition().acquisition()).equals(JSON.valueToTree(acquired.acquisition()))
                            && JSON.valueToTree(command.acquisition().cleanup()).equals(JSON.valueToTree(acquired.cleanup())));
                    boolean allowed = decision.decision() == com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization
                            .Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED;
                    try { acquisition(allowed); } catch (IOException failure) { throw unchecked(); }
                    require(!allowed || downstreamAllowed);
                }
                return decision; // The same production authorization, before any cache read/fill.
            }
        };
    }

    private void acquisition(boolean cacheAllowed) throws IOException {
        require(!acquisitionSent); acquisitionSent = true;
        Boolean currentPublic = acquired.document() != null
                && acquired.access().decision() == AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW ? Boolean.TRUE : null;
        boolean cleaned = acquired.cleanup().status() == CleanupStatus.SUCCEEDED;
        boolean rights = inputs.get(job).processingRights() && clock.instant().isBefore(inputs.get(job).expiresAt());
        var facts = new LinkedHashMap<String, Object>();
        facts.put("jobSeq", job); facts.put("public", currentPublic); facts.put("rights", rights);
        facts.put("cleaned", cleaned); facts.put("cacheRights", cacheAllowed);
        if (currentPublic == null || !cleaned || !actorSettled) {
            sink.send("ACQUISITION_SETTLE", facts); return;
        }
        long remaining = Duration.ofSeconds(120).toNanos() - (System.nanoTime() - began);
        if (remaining <= 0) throw denied();
        try {
            JsonNode grant = grants.request("ACQUISITION_SETTLE", facts, "acquisition/" + job,
                    Duration.ofNanos(remaining), false);
            boolean expected = currentPublic && rights && cacheAllowed;
            if (!grant.path("allowed").isBoolean() || grant.path("allowed").asBoolean() != expected) throw denied();
            downstreamAllowed = expected;
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw denied(); }
    }

    private static boolean completeCaption(CaptionAcquisitionResult result) {
        return result != null && result.readyForExtraction() && result.document().caption().status() == CaptionStatus.COLLECTED;
    }
    private static String id(JsonNode value) {
        return value.isString() && value.asText().matches("[A-Za-z0-9_-]{1,64}") ? value.asText() : null;
    }
    private static String retained(JsonNode value, String previous) { String next = id(value); return next == null ? previous : next; }
    private static IOException denied() { return new IOException("pilot acquisition evidence unconfirmed"); }
    private static UncheckedIOException unchecked() { return new UncheckedIOException(denied()); }
    private static void require(boolean value) { if (!value) throw unchecked(); }
    @Override public String toString() { return "PaidPilotAcquisitionPolicy[redacted]"; }
}
