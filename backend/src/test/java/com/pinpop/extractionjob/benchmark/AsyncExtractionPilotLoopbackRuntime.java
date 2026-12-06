package com.pinpop.extractionjob.benchmark;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.time.Clock;
import java.util.*;
import java.lang.reflect.*;
import java.util.function.LongSupplier;

import com.pinpop.extraction.infrastructure.apify.*;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOutboxStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.placeresolution.application.port.in.PrepareAsyncPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.placeresolution.infrastructure.kakao.*;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

/** Opt-in fixture launcher, excluded from the closed live bundle. No external transport. */
public final class AsyncExtractionPilotLoopbackRuntime {
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !Set.of("api", "worker").contains(args[0])
                || !Set.of("complete", "hard-stop", "settled-preparation", "settled-completion-exception",
                        "settled-completion-rejected", "settled-result-reads", "settled-hard-stop",
                        "settled-active-lease").contains(args[1]))
            throw new IllegalArgumentException("fixture role/scenario");
        PrintStream diagnostic = System.err;
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        java.nio.file.Path diagnostics = null;
        var config = new ObjectMapper().readTree("""
            {"providerConcurrentCap":{"apify":1,"gemini":1,"kakao":2},
             "providerDelayMillis":{"apify":5,"gemini":5,"kakao":5}}
            """);
        try (var channel = PaidPilotChannel.inherited(args[0]);
             var providers = new SyntheticProviders(config, () -> {
                 if (!Set.of("hard-stop", "settled-hard-stop").contains(args[1])) return;
                 // This marker is written only by the loopback HTTP server after
                 // receiving the actual create body, before returning a run ID.
                 var marker = java.nio.file.Path.of(channel.binding().path("targets").path("proofDirectory").asText(), "fixture-create-received");
                 try {
                     java.nio.file.Files.createFile(marker, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                             java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
                     Thread.sleep(5000);
                 } catch (IOException failure) { throw new UncheckedIOException(failure); }
                 catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("fixture interrupted"); }
             });
             var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                     .followRedirects(HttpClient.Redirect.NEVER).build()) {
            diagnostics = java.nio.file.Path.of(channel.binding().path("targets").path("proofDirectory").asText(), "fixture-failure-" + args[0] + ".txt");
            for (var provider : channel.binding().path("providers")) {
                if (!"synthetic-fixture".equals(new ObjectMapper().readTree(provider.asText()).path("credential").asText()))
                    throw new IllegalArgumentException("fixture credentials only");
            }
            var resultDiagnostic = java.nio.file.Path.of(channel.binding().path("targets").path("proofDirectory").asText(), "fixture-result-api.txt");
            PaidPilotRuntime.execute(args[0], channel, context -> {
                if (args[0].equals("worker") && args[1].startsWith("settled-"))
                    context.getBeanFactory().addBeanPostProcessor(new LoopbackFailures(args[1],
                            context.getBeanFactory(), UUID.fromString(channel.binding().path("targets").path("campaign").asText()),
                            java.nio.file.Path.of(channel.binding().path("targets").path("proofDirectory").asText())));
                if (args[0].equals("api") && args[1].equals("settled-result-reads"))
                    context.getBeanFactory().addBeanPostProcessor(new LoopbackResultReads(
                            context.getBeanFactory(), UUID.fromString(channel.binding().path("targets").path("campaign").asText())));
                context.getBeanFactory().addBeanPostProcessor(new LoopbackTransports(client, providers.origin(), resultDiagnostic));
            });
        } catch (Throwable error) {
            // All inputs are synthetic, but retain the same redacted diagnostic boundary.
            var safe = new StringBuilder();
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                safe.append(cause.getClass().getName()).append("\n");
                Arrays.stream(cause.getStackTrace()).limit(4).forEach(frame -> safe.append(frame).append("\n"));
                diagnostic.println("fixture failure type: " + cause.getClass().getName());
                Arrays.stream(cause.getStackTrace()).limit(4).forEach(frame -> diagnostic.println(frame.toString()));
            }
            if (diagnostics != null) {
                java.nio.file.Files.writeString(diagnostics, safe.toString());
                java.nio.file.Files.setPosixFilePermissions(diagnostics, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            }
            System.exit(1);
        }
    }

    /** One-shot failures at the actual prepared result/store boundary; fixture jar only. */
    private static final class LoopbackFailures implements BeanPostProcessor {
        private final String scenario;
        private final BeanFactory beans;
        private final Set<UUID> requests;
        private final Set<UUID> fired = Collections.synchronizedSet(new HashSet<>());
        private final UUID activeLeaseRequest;
        private final java.nio.file.Path proofDirectory;

        LoopbackFailures(String scenario, BeanFactory beans, UUID campaign, java.nio.file.Path proofDirectory) {
            this.scenario = scenario; this.beans = beans;
            this.requests = Set.of(PaidPilotDirectory.clientRequest(campaign, 1),
                    PaidPilotDirectory.clientRequest(campaign, 10));
            this.activeLeaseRequest = PaidPilotDirectory.clientRequest(campaign, 0);
            this.proofDirectory = proofDirectory;
        }

        private boolean selected(UUID jobId) {
            UUID request = beans.getBean(JdbcClient.class).sql("""
                select client_request_id from pinpop.extraction_jobs where id = :id
                """).param("id", jobId).query(UUID.class).single();
            return requests.contains(request) && fired.add(request);
        }

        @Override public Object postProcessAfterInitialization(Object bean, String name) {
            if (name.equals("runExtractionJobUseCase") && scenario.equals("settled-active-lease")) {
                var original = (RunExtractionJobUseCase) bean;
                return (RunExtractionJobUseCase) jobId -> {
                    var outcome = original.run(jobId);
                    UUID request = beans.getBean(JdbcClient.class).sql("""
                        select client_request_id from pinpop.extraction_jobs where id = :id
                        """).param("id", jobId).query(UUID.class).single();
                    if (!request.equals(activeLeaseRequest)) return outcome;
                    if (outcome != RunExtractionJobUseCase.Outcome.ACK)
                        throw new IllegalStateException("fixture expected original ACK");
                    // Acquire through the production coordinator wrapped by the pilot.
                    // The original lease is deliberately still active when ACK returns.
                    var coordinator = beans.getBean(ProviderConcurrencyCoordinator.class);
                    var admission = coordinator.acquireRequest(new RequestAdmissionCommand(
                            ProviderRoute.PLACE_RESOLUTION, System.nanoTime() + Duration.ofSeconds(20).toNanos(), () -> false));
                    if (!(admission instanceof AdmissionResult.Granted granted) || !granted.lease().isActive())
                        throw new IllegalStateException("fixture original lease unavailable");
                    try {
                        java.nio.file.Files.createFile(proofDirectory.resolve("fixture-active-original-lease"),
                                java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
                    } catch (IOException failure) { granted.lease().close(); throw new UncheckedIOException(failure); }
                    Thread.ofVirtual().start(() -> {
                        try { Thread.sleep(1500); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                        granted.lease().close();
                    });
                    return outcome;
                };
            }
            if (name.equals("runExtractionJobUseCase") && Set.of("settled-preparation", "settled-result-reads").contains(scenario)) {
                var store = beans.getBean(ExtractionJobWorkerStore.class);
                var legacy = beans.getBean(PrepareAsyncPlaceCandidatesUseCase.class);
                var quality = beans.getBean(PrepareQualityPlaceCandidatesUseCase.class);
                var clock = beans.getBean(Clock.class);
                var observation = beans.getBean(ExtractionJobObservation.class);
                return new ExtractionJobWorkerService(store, command -> {
                    var prepared = legacy.prepare(command);
                    if (selected(UUID.fromString(command.requestId()))) throw new IllegalStateException("fixture preparation exception");
                    return prepared;
                }, clock).withQuality((owner, command) -> {
                    var prepared = quality.prepareQuality(owner, command);
                    if (selected(UUID.fromString(command.requestId()))) throw new IllegalStateException("fixture preparation exception");
                    return prepared;
                }).withObservation(observation);
            }
            if (name.equals("extractionJobWorkerStore") && Set.of("settled-completion-exception", "settled-completion-rejected").contains(scenario)) {
                var original = (ExtractionJobWorkerStore) bean;
                var interfaces = original instanceof ExtractionJobOutboxStore
                        ? new Class<?>[] { ExtractionJobWorkerStore.class, ExtractionJobOutboxStore.class }
                        : new Class<?>[] { ExtractionJobWorkerStore.class };
                return Proxy.newProxyInstance(original.getClass().getClassLoader(), interfaces, (proxy, method, args) -> {
                    if (method.getName().equals("toString")) return "LoopbackFailureStore[redacted]";
                    if (method.getName().equals("complete") && args != null && args.length > 0
                            && args[0] instanceof ExtractionJobWorkerStore.Lease lease && selected(lease.jobId())) {
                        if (scenario.equals("settled-completion-rejected")) return false;
                        throw new IllegalStateException("fixture completion exception");
                    }
                    try { return method.invoke(original, args); }
                    catch (InvocationTargetException failure) { throw failure.getCause(); }
                });
            }
            return bean;
        }
    }

    /** API fixture returns one real typed 503 and one delayed real result response. */
    private record LoopbackResultReads(BeanFactory beans, UUID campaign) implements BeanPostProcessor {
        @Override public Object postProcessAfterInitialization(Object bean, String name) {
            if (!name.equals("extractionJobResultUseCase")) return bean;
            var original = (ExtractionJobResultUseCase) bean;
            return new ExtractionJobResultUseCase() {
                @Override public Result read(UUID owner, UUID job) { return apply(owner, job, false); }
                @Override public Result readV2(UUID owner, UUID job) { return apply(owner, job, true); }
                private Result apply(UUID owner, UUID job, boolean quality) {
                    UUID request = beans.getBean(JdbcClient.class).sql("""
                        select client_request_id from pinpop.extraction_jobs where id = :id
                        """).param("id", job).query(UUID.class).single();
                    if (request.equals(PaidPilotDirectory.clientRequest(campaign, 0)))
                        return new Rejected(Reason.INTERNAL_RETRYABLE);
                    if (request.equals(PaidPilotDirectory.clientRequest(campaign, 4))) {
                        try { Thread.sleep(6500); }
                        catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt(); throw new IllegalStateException("fixture result wait interrupted");
                        }
                    }
                    return quality ? original.readV2(owner, job) : original.read(owner, job);
                }
            };
        }
    }

    private record LoopbackTransports(HttpClient client, URI origin, java.nio.file.Path resultDiagnostic) implements BeanPostProcessor {
        @Override public Object postProcessAfterInitialization(Object bean, String name) {
            return switch (name) {
                case "extractionJobResultUseCase" -> new ExtractionJobResultUseCase() {
                    private final ExtractionJobResultUseCase delegate = (ExtractionJobResultUseCase) bean;
                    @Override public Result read(UUID owner, UUID job) { return observed(delegate.read(owner, job)); }
                    @Override public Result readV2(UUID owner, UUID job) { return observed(delegate.readV2(owner, job)); }
                    private Result observed(Result result) {
                        String code = result instanceof Rejected rejected ? rejected.reason().name() : result.getClass().getSimpleName();
                        try {
                            java.nio.file.Files.writeString(resultDiagnostic, code + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                            java.nio.file.Files.setPosixFilePermissions(resultDiagnostic, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                        } catch (IOException failure) { throw new UncheckedIOException(failure); }
                        return result;
                    }
                };
                case "apifyHttpTransport" -> (ApifyHttpTransport) (request, cap) ->
                        new JdkApifyHttpTransport(client).send(map(request, "api.apify.com"), cap);
                case "geminiHttpTransport" -> new GeminiHttpTransport() {
                    @Override public GeminiBoundedResponse send(HttpRequest request, int cap)
                            throws IOException, InterruptedException, GeminiResponseTooLargeException, GeminiProtocolException {
                        var response = new JdkGeminiHttpTransport(client).send(map(request, "generativelanguage.googleapis.com"), cap);
                        if (response.statusCode() != 200) return response;
                        // Explicit synthetic Standard billing evidence on the real HTTP response path.
                        // The separate fixture jar owns this mutation; live delegates are unchanged.
                        var json = new ObjectMapper();
                        var body = (tools.jackson.databind.node.ObjectNode) json.readTree(response.body());
                        body.put("modelVersion", "gemini-3.5-flash-lite");
                        var usage = (tools.jackson.databind.node.ObjectNode) body.path("usageMetadata");
                        usage.put("thoughtsTokenCount", 3); usage.put("totalTokenCount", 203);
                        usage.put("cachedContentTokenCount", 80); usage.put("serviceTier", "standard");
                        return new GeminiBoundedResponse(200, json.writeValueAsBytes(body));
                    }
                    @Override public void close() { }
                };
                case "kakaoHttpTransport" -> new KakaoHttpTransport() {
                    @Override public KakaoBoundedResponse send(HttpRequest request, int cap)
                            throws IOException, InterruptedException, KakaoResponseTooLargeException, KakaoTransportProtocolException {
                        return new JdkKakaoHttpTransport(client).send(map(request, "dapi.kakao.com"), cap);
                    }
                    @Override public KakaoBoundedResponse send(HttpRequest request, int cap, long deadline, LongSupplier clock)
                            throws IOException, InterruptedException, KakaoResponseTooLargeException, KakaoTransportProtocolException {
                        return new JdkKakaoHttpTransport(client).send(map(request, "dapi.kakao.com"), cap, deadline, clock);
                    }
                    @Override public void close() { }
                };
                default -> bean;
            };
        }
        private HttpRequest map(HttpRequest request, String expectedHost) throws IOException {
            URI actual = request.uri();
            if (!"https".equals(actual.getScheme()) || !expectedHost.equals(actual.getHost())
                    || actual.getUserInfo() != null || actual.getPort() != -1
                    || !"http".equals(origin.getScheme()) || !"127.0.0.1".equals(origin.getHost()))
                throw new IOException("non-fixture route denied");
            URI destination = URI.create(origin + actual.getRawPath()
                    + (actual.getRawQuery() == null ? "" : "?" + actual.getRawQuery()));
            var mapped = HttpRequest.newBuilder(destination).method(request.method(),
                    request.bodyPublisher().orElse(HttpRequest.BodyPublishers.noBody()));
            request.timeout().ifPresent(mapped::timeout);
            request.headers().map().forEach((key, values) -> {
                if (!Set.of("host", "content-length").contains(key.toLowerCase(Locale.ROOT)))
                    values.forEach(value -> mapped.header(key, value));
            });
            return mapped.build();
        }
    }
    private AsyncExtractionPilotLoopbackRuntime() { }
}
