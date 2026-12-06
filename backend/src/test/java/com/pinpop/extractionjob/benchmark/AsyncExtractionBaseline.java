package com.pinpop.extractionjob.benchmark;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.application.service.*;
import com.pinpop.extraction.infrastructure.apify.*;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import com.pinpop.extractionjob.api.ExtractionJobController;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.service.*;
import com.pinpop.extractionjob.bootstrap.BaselineRuntimeComposition;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.observability.MicrometerExtractionJobObservation;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.extractionjob.worker.messaging.*;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.modelinference.application.service.*;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.application.service.asyncselection.AsyncPlaceResultProjectionService;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.bootstrap.*;
import com.pinpop.placeresolution.infrastructure.context.*;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import com.pinpop.placeresolution.infrastructure.kakao.*;
import com.pinpop.providerconcurrency.application.service.*;
import com.pinpop.providerconcurrency.infrastructure.observability.MicrometerProviderConcurrencyObservationAdapter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.ObjectMapper;

/** Opt-in real storage/queue/pipeline baseline; all external provider transports are loopback-only. */
public final class AsyncExtractionBaseline {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Clock CLOCK = Clock.systemUTC();
    private static final String POSTGRES = "pinpop-postgres:18.4-pgvector0.8.2", RABBIT = "rabbitmq:4.1.4-management";
    private static final Path FIXTURE = Path.of("src/test/resources/async-extraction-capacity/synthetic-v1.json");

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].equals("synthetic"))
            throw new IllegalArgumentException("usage: synthetic <aggregate-output.json>; live execution requires the separately approved pilot supervisor");
        var source = SourceIdentity.capture();
        byte[] fixture = Files.readAllBytes(FIXTURE);
        var plan = JSON.readTree(fixture);
        var repetitions = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < plan.path("repetitions").asInt(); i++) repetitions.add(measure(plan));
        if (!repetitions.get(0).get("providerCalls").equals(repetitions.get(1).get("providerCalls")))
            throw new IllegalStateException("synthetic semantic results were not reproduced");
        if (!source.equals(SourceIdentity.capture())) throw new IllegalStateException("source changed during measurement");
        var report = new LinkedHashMap<String, Object>();
        report.put("schemaVersion", "async-extraction-baseline.v1");
        report.put("sourceRef", source.ref());
        report.put("sourceFilesSha256", source.digest());
        report.put("sourceDirty", source.dirty());
        report.put("fixtureSha256", digest(fixture)); report.put("seed", plan.path("seed").asInt());
        report.put("runtime", Map.of("java", System.getProperty("java.version"), "os", System.getProperty("os.name"),
                "arch", System.getProperty("os.arch"), "processors", Runtime.getRuntime().availableProcessors(),
                "jvmMaxMemoryBytes", Runtime.getRuntime().maxMemory(), "postgres", POSTGRES, "rabbitmq", RABBIT,
                "consumerCount", 1, "prefetch", 1, "migrationRange", migrationRange()));
        report.put("repetitions", repetitions);
        report.put("externalProviderCalls", 0);
        report.put("limitations", List.of("Synthetic provider delays are not live latency", "API timing covers handler decoding through response construction",
                "No production throughput or cost claim", "Small-sample p95 is descriptive", "Terminal timing is published only after commit"));
        Path output = Path.of(args[1]); Files.createDirectories(output.toAbsolutePath().getParent());
        Files.writeString(output, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
        System.out.println("Synthetic baseline written; two independent disposable repetitions, external provider calls=0");
    }

    private static Map<String, Object> measure(tools.jackson.databind.JsonNode plan) throws Exception {
        var registry = new SimpleMeterRegistry();
        registry.config().meterFilter(new io.micrometer.core.instrument.config.MeterFilter() {
            @Override public io.micrometer.core.instrument.distribution.DistributionStatisticConfig configure(
                    io.micrometer.core.instrument.Meter.Id id, io.micrometer.core.instrument.distribution.DistributionStatisticConfig config) {
                return id.getName().equals("pinpop.provider.http")
                        ? io.micrometer.core.instrument.distribution.DistributionStatisticConfig.builder().percentiles(0.5, 0.95).build().merge(config) : config;
            }
        });
        Metrics.addRegistry(registry);
        var samples = new ArrayList<BaselineSummary.Sample>();
        var closedDiagnostics = new ArrayList<String>();
        var pending = new ArrayList<Pending>();
        var arrivals = new ArrayList<Map<String, Object>>();
        var readOutcomes = new TreeMap<String, Integer>();
        var successfulReads = new HashSet<UUID>();
        var apiTimings = new CopyOnWriteArrayList<Timing>();
        var apiMetrics = new MicrometerExtractionJobObservation(registry, "api");
        ExtractionJobObservation apiObservation = (stage, profile, outcome, nanos) -> {
            apiMetrics.record(stage, profile, outcome, nanos);
            apiTimings.add(new Timing(stage.name(), profile.name(), outcome.name(), nanos));
        };
        var workerObservation = new MicrometerExtractionJobObservation(registry, "worker");
        var terminalTimings = new CopyOnWriteArrayList<Timing>();
        var permitTimings = new CopyOnWriteArrayList<Timing>();
        ExtractionJobObservation observation = (stage, profile, outcome, nanos) -> {
            workerObservation.record(stage, profile, outcome, nanos);
            terminalTimings.add(new Timing(stage.name(), profile.name(), outcome.name(), nanos));
        };
        var postgresImage=org.testcontainers.utility.DockerImageName.parse(new org.testcontainers.images.builder.ImageFromDockerfile(POSTGRES,false)
                .withFileFromPath("Dockerfile",Path.of("..","infra","postgresql","Dockerfile")).get()).asCompatibleSubstituteFor("postgres");
        try (var postgres = new PostgreSQLContainer(postgresImage).withDatabaseName("pinpop_baseline")
                     .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString());
             var rabbit = new RabbitMQContainer(RABBIT);
             var providers = new SyntheticProviders(plan);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            postgres.start(); rabbit.start();
            var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var jdbc = JdbcClient.create(dataSource);
            try (var paths = Files.list(Path.of("../infra/postgresql/sql")); var connection = dataSource.getConnection()) {
                for (var path : paths.filter(p -> p.getFileName().toString().matches("V[0-9]+__.*\\.sql"))
                        .sorted(Comparator.comparingInt(p -> Integer.parseInt(p.getFileName().toString().split("__")[0].substring(1)))).toList()) {
                    try (var statement = connection.createStatement()) { statement.execute(Files.readString(path)); }
                }
            }
            var tx = new TransactionTemplate(new JdbcTransactionManager(dataSource));
            var random = new SecureRandom(); byte[] key = new byte[32]; random.nextBytes(key);
            var cipher = new AesGcmExtractionDataCipher(Map.of("synthetic", key), "synthetic", random);
            var digests = new InMemoryExtractionDigestKeys(Map.of("synthetic", key), "synthetic");
            var keyring = PlaceSaveProofKeyring.parse("synthetic=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key), "synthetic");
            var budget = new PaidProviderBudgetReservationService(new TransactionalPaidProviderBudget(
                    new JdbcPaidProviderBudget(jdbc, new PaidAdmissionPolicy(true, 100, 1, 100, 100, 100, 1000)), tx));
            var store = new JdbcExtractionJobWorkerStore(jdbc, tx, cipher, digests, JSON, true,
                    () -> budget.reserve(PaidExtractionOperation.ASYNC_WORKER).accepted()).withObservation(observation);
            var admission = new ExtractionJobService(new JdbcExtractionJobStore(jdbc, tx, cipher, digests),
                    new NormalizeInstagramUrlService(), new ExtractionJobCursorCodec(digests, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),
                    CLOCK, true, true).withQualityAcceptance(() -> true).withObservation(apiObservation);
            var connections = new CachingConnectionFactory(rabbit.getHost(), rabbit.getAmqpPort());
            connections.setUsername(rabbit.getAdminUsername()); connections.setPassword(rabbit.getAdminPassword());
            var permitMetrics = new MicrometerProviderConcurrencyObservationAdapter(registry);
            var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, event -> {
                permitMetrics.observe(event);
                if (event.durationNanos() != null) permitTimings.add(new Timing(event.metricName() + "/" + event.stage(),
                        event.route(), event.outcome(), event.durationNanos()));
            });
            var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
            try (var cache = new JdbcSourceContextCacheAdapter(dataSource);
                 var geminiTransport = new JdkGeminiHttpTransport(http);
                 var kakaoTransport = new JdkKakaoHttpTransport(http)) {
                var apifyTransport = new JdkApifyHttpTransport(http);
                var acquisition = new CaptionAcquisitionWorkflow(() -> new CaptionAcquisitionPreflight.Ready(
                        new ApifyExecutionContext(new ApifyConfiguration("synthetic-only", "1.2.3", new BigDecimal("0.05")))),
                        coordinator, new ApifyCaptionAcquisitionAdapter(new ApifyClient(URI.create(providers.origin() + "/v2"),
                            (request, cap) -> { loopback(request.uri(), providers.origin()); return apifyTransport.send(request, cap); },
                            JSON, CLOCK, System::nanoTime, ProviderObservationSink.noOp())), executor);
                var prompt = new StructuredPromptService(Optional.of(new GeminiModelTransport(new GeminiExchange(
                        (request, cap) -> { loopback(request.uri(), providers.origin()); return geminiTransport.send(request, cap); }),
                        new NetworkntModelOutputSchemaValidator(), JSON)), coordinator, System::nanoTime);
                var readiness = new ModelInferenceReadinessService(() -> new ModelProviderResolution.Resolved(
                        new ModelProviderSnapshot("synthetic-only", providers.origin(), Duration.ofSeconds(5))));
                var v2Bridge = new ModelInferenceCollectionContextBridge(prompt);
                var v1Proof = new PlaceSaveProofService(keyring, CLOCK, random);
                var v2Proof = new PlaceSaveProofV2Service(v1Proof, keyring, CLOCK, random, cache);
                var authority = new JdbcExtractionSelectionAuthority(jdbc, () -> true, tx);
                var qualityProof = new PlaceSaveProofV4Service(keyring, CLOCK, random, v2Proof, null, cache, authority::permits);
                try (var lookup = new KakaoLookupDispatcher(new KakaoPlaceLookupAdapter(
                        (request, cap) -> { loopback(request.uri(), providers.origin()); return kakaoTransport.send(request, cap); },
                        providers.origin(), "synthetic-only"), coordinator)) {
                    var pipeline = new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true, true, true, true, true),
                            new NormalizeInstagramUrlService(), readiness, acquisition, v2Bridge, lookup, coordinator, v1Proof,
                            syntheticRights(), () -> true, v2Bridge, identity(new SourceContextProfileV2().extraction()), cache, v2Proof);
                    var quality = new QualityPlaceCandidateResolutionService(pipeline, new ModelInferenceSourceEntryBridge(prompt),
                            new SourceContextProfileV3().extraction(), identity(new SourceContextProfileV3().extraction()),
                            () -> true, () -> true, () -> qualityProof, CLOCK);
                    var worker = new ExtractionJobWorkerService(store, pipeline, CLOCK).withQuality(quality).withObservation(observation);
                    var results = new ExtractionJobResultService(new JdbcExtractionJobResultService(jdbc, cipher, JSON, true),
                            new AsyncPlaceResultProjectionService(cache), v2Proof).withQuality(qualityProof);
                    var beans = new StaticListableBeanFactory(); beans.addBean("admission", admission); beans.addBean("results", results);
                    var controller = new ExtractionJobController(beans.getBeanProvider(ExtractionJobUseCase.class),
                            beans.getBeanProvider(ExtractionJobResultUseCase.class), CLOCK, new ExtractionJobAdmissionObservationService(apiObservation));
                    var publisher = new ExtractionJobRabbitPublisher(connections, new ExtractionJobMessageCodec());
                    var relay = new ExtractionJobOutboxRelayService(store, publisher::publish, CLOCK);
                    var consumer = BaselineRuntimeComposition.consumer(connections, worker);
                    var relayExecutor = Executors.newSingleThreadScheduledExecutor();
                    var relayFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
                    relayExecutor.scheduleWithFixedDelay(() -> {
                        try { relay.runOnce(); } catch (Throwable failure) { relayFailure.compareAndSet(null, failure); }
                    }, 0, 20, TimeUnit.MILLISECONDS);
                    try {
                        var inputs = new ArrayList<OfferedInput>();
                        for (var profileNode : plan.path("profiles")) for (var scenarioNode : plan.path("scenarios")) {
                            UUID owner = UUID.randomUUID();
                            jdbc.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id", owner).update();
                            inputs.add(new OfferedInput(inputs.size(), owner, UUID.randomUUID(), UUID.randomUUID(),
                                    ExtractionResultProfile.valueOf(profileNode.asText()), scenarioNode.asText()));
                        }
                        // All owners and callers exist before the clock starts. Each finite caller
                        // waits independently; neither a previous 202 nor a replay controls arrivals.
                        long start = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(100);
                        var offered = new ArrayList<Future<OfferedResponse>>();
                        for (var input : inputs) offered.add(executor.submit(() -> {
                            long due = start + input.ordinal() * plan.path("arrivalIntervalMillis").asLong() * 1_000_000L;
                            long remaining;
                            while ((remaining = due-System.nanoTime()) > 0) TimeUnit.NANOSECONDS.sleep(remaining);
                            long at = System.nanoTime();
                            String url = input.scenario().equals("Invalid") ? "invalid" : "https://www.instagram.com/p/Bench" + input.scenario() + "/";
                            var response = create(controller, input.owner(), input.session(), input.request(), url, input.profile());
                            if (input.scenario().equals("Success") && response.getStatusCode().value() == 202) {
                                var replay = create(controller, input.owner(), input.session(), input.request(), url, input.profile());
                                if (replay.getStatusCode().value() != 202 || !JSON.readTree(replay.getBody()).path("jobId").asText().equals(JSON.readTree(response.getBody()).path("jobId").asText()))
                                    throw new IllegalStateException("same-key replay did not preserve its Job");
                            }
                            return new OfferedResponse(input, due, at, response);
                        }));
                        for (var future : offered) {
                            var event = future.get(30, TimeUnit.SECONDS);
                            var input = event.input(); var profile = input.profile(); String scenario = input.scenario();
                            var response = event.response();
                            arrivals.add(Map.of("ordinal", input.ordinal(), "profile", profile.name(), "scenario", scenario,
                                    "scheduledMillis", (event.due()-start)/1e6, "offeredMillis", (event.at()-start)/1e6,
                                    "latenessMillis", Math.max(0, event.at()-event.due())/1e6, "httpStatus", response.getStatusCode().value()));
                            if (response.getStatusCode().value() != 202) {
                                if (!scenario.equals("Invalid") || response.getStatusCode().value() != 400)
                                    throw new IllegalStateException("unexpected synthetic admission outcome: " + response.getStatusCode().value());
                                samples.add(new BaselineSummary.Sample(true, BaselineSummary.Outcome.REJECTED, null, 0, false, false));
                            } else {
                                var body = JSON.readTree(response.getBody());
                                UUID id = UUID.fromString(body.path("jobId").asText());
                                pending.add(new Pending(input.owner(), id, profile, scenario));
                            }
                        }
                        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
                        while (jdbc.sql("select count(*) from pinpop.extraction_jobs where status in ('QUEUED','PROCESSING')").query(Integer.class).single() > 0) {
                            if (relayFailure.get() != null) throw new IllegalStateException("synthetic outbox failed", relayFailure.get());
                            if (System.nanoTime() >= deadline) throw new IllegalStateException("synthetic baseline drain deadline exceeded");
                            Thread.sleep(25);
                        }
                        for (var item : pending) {
                            var terminal = jdbc.sql("select status, failure_code, extract(epoch from (completed_at-accepted_at))*1000 as elapsed, extract(epoch from (clock_timestamp()-accepted_at))*1000 as upper_bound from pinpop.extraction_jobs where id=:id")
                                    .param("id", item.job()).query((row, number) -> new Terminal(row.getString(1), row.getString(2), Math.max(0, row.getLong(3)), row.getLong(4))).single();
                            if (terminal.committedReadUpperBoundMillis() > BaselineSummary.DEADLINE_MILLIS)
                                throw new IllegalStateException("commit deadline cannot be certified by the bounded durable read");
                            var read = item.profile() == ExtractionResultProfile.QUALITY_V2 ? results.readV2(item.owner(), item.job()) : results.read(item.owner(), item.job());
                            int candidates = 0; boolean proof = false; boolean partial = false;
                            if (read instanceof ExtractionJobResultUseCase.Found found) { candidates = found.selection().places().stream().mapToInt(p -> p.candidates().size()).sum(); proof = found.saveProof() != null; }
                            if (read instanceof ExtractionJobResultUseCase.QualityFound found) {
                                candidates = found.selection().candidateCount(); proof = found.saveProof() != null;
                                partial = candidates > 0 && found.selection().places().stream().anyMatch(p -> p.lookup().candidates().isEmpty());
                            }
                            var crossOwner = results.readV2(UUID.randomUUID(), item.job());
                            if (!(crossOwner instanceof ExtractionJobResultUseCase.Rejected denied) || denied.reason() != ExtractionJobResultUseCase.Reason.NOT_FOUND)
                                throw new IllegalStateException("cross-owner result leak");
                            readOutcomes.merge(item.profile() + "/" + (read instanceof ExtractionJobResultUseCase.Rejected rejected ? rejected.reason().name()
                                    : proof ? "PROOF_ISSUED" : "NO_PROOF"), 1, Integer::sum);
                            if (candidates > 0 && proof) successfulReads.add(item.job());
                            var outcome = "PROCESSING_OUTCOME_UNKNOWN".equals(terminal.failure()) ? BaselineSummary.Outcome.UNKNOWN : BaselineSummary.Outcome.valueOf(terminal.status());
                            samples.add(new BaselineSummary.Sample(true, outcome, terminal.elapsed(), candidates, proof, partial));
                            closedDiagnostics.add(item.profile()+"/"+item.scenario()+"/"+terminal.status()+"/"+terminal.failure()+"/candidates="+candidates+"/proof="+proof
                                    + "/read=" + (read instanceof ExtractionJobResultUseCase.Rejected rejected ? rejected.reason().name() : "FOUND"));
                        }
                    } finally { relayExecutor.shutdownNow(); consumer.stop(); consumer.destroy(); }
                }
                var report = new LinkedHashMap<String, Object>();
                var summary = BaselineSummary.summarize(samples).withCommittedLatencies(terminalTimings.stream()
                        .filter(t -> t.stage().equals("ACCEPT_TO_TERMINAL")).map(t -> TimeUnit.NANOSECONDS.toMillis(t.nanos())).toList());
                // Independently join committed DB eligibility with successful authenticated result reads.
                long independentValid = jdbc.sql("select id from pinpop.extraction_jobs where status='READY' and completed_at <= accepted_at + interval '15 minutes'")
                        .query(UUID.class).list().stream().filter(successfulReads::contains).count();
                int independentOffered = jdbc.sql("select count(*) from pinpop.extraction_jobs").query(Integer.class).single()
                        + (int) arrivals.stream().filter(a -> (int)a.get("httpStatus") != 202).count();
                if (summary.offeredNew() != 16 || summary.offeredNew() != independentOffered || summary.validReady() != independentValid
                        || summary.validReady() != 7 || summary.partialValidReady() != 1 || summary.rejected() != 2
                        || summary.failed() != 4 || summary.unknown() != 0 || summary.terminal() != 14
                        || readOutcomes.getOrDefault("QUALITY_V2/RESULT_PROJECTION_INVALID", 0) != 1)
                    throw new IllegalStateException("independent denominator reconciliation failed: " + summary + "; " + closedDiagnostics);
                report.put("outcomes", summary); report.put("validReadyRatio", summary.validReadyRatio());
                report.put("arrivals", arrivals); report.put("resultReadOutcomes", readOutcomes);
                report.put("independentReconciliation", Map.of("offeredNew", independentOffered, "validReady", independentValid));
                report.put("sameKeyReplaysExcluded", 4); report.put("providerCalls", providers.counts()); report.put("providerMaximumConcurrent", providers.maxima());
                report.put("reservedV12Units", jdbc.sql("select coalesce(sum(apify_used),0) as apify, coalesce(sum(gemini_used),0) as gemini, coalesce(sum(kakao_used),0) as kakao from pinpop.paid_extraction_budget_windows")
                        .query((row, number) -> Map.of("apify", row.getInt(1), "gemini", row.getInt(2), "kakao", row.getInt(3))).single());
                report.put("stageTimings", timingSummary(terminalTimings));
                report.put("permitTimings", timingSummary(permitTimings));
                report.put("containerImages", Map.of("postgres", postgres.getContainerInfo().getImageId(), "rabbitmq", rabbit.getContainerInfo().getImageId()));
                report.put("httpTimings", registry.getMeters().stream().filter(m -> m instanceof io.micrometer.core.instrument.Timer && m.getId().getName().equals("pinpop.provider.http"))
                        .map(m -> { var timer = (io.micrometer.core.instrument.Timer)m; return Map.of("provider", m.getId().getTag("provider"), "operation", m.getId().getTag("operation"),
                                "outcome", m.getId().getTag("outcome"), "calls", timer.count(), "totalMillis", timer.totalTime(TimeUnit.MILLISECONDS),
                                "approxP50Millis", timer.percentile(0.5, TimeUnit.MILLISECONDS), "approxP95Millis", timer.percentile(0.95, TimeUnit.MILLISECONDS)); }).toList());
                report.put("acceptedHandlerTimings", timingSummary(apiTimings));
                if (apiTimings.stream().filter(t -> t.stage().equals("ADMISSION_COMMIT") && t.outcome().equals("ACCEPTED")).count() != 14
                        || apiTimings.stream().filter(t -> t.stage().equals("ADMISSION_COMMIT") && t.outcome().equals("REPLAY")).count() != 4)
                    throw new IllegalStateException("new/replay admission accounting mismatch");
                var actualCalls = new TreeMap<String, Integer>();
                registry.find("pinpop.provider.http").timers().forEach(t -> actualCalls.merge(t.getId().getTag("provider") + "." + t.getId().getTag("operation"), (int)t.count(), Integer::sum));
                if (!actualCalls.equals(providers.counts())) throw new IllegalStateException("HTTP counter reconciliation failed");
                providers.maxima().forEach((provider, maximum) -> {
                    if (maximum > plan.path("providerConcurrentCap").path(provider).asInt()) throw new IllegalStateException("provider cap exceeded");
                });
                report.put("cost", Map.of("actualProviderChargeUsd", 0, "syntheticApifyCreateCeilingUsd", actualCalls.get("apify.create") * 0.05,
                        "estimatedGeminiTokens", actualCalls.get("gemini.generate") * 200,
                        "pricing", "Synthetic Apify config ceiling only; Gemini/Kakao monetary rates unmeasured. Not a live bill."));
                return report;
            } finally { connections.destroy(); coordinator.close(); http.close(); }
        } finally { Metrics.removeRegistry(registry); registry.close(); }
    }

    private static org.springframework.http.ResponseEntity<byte[]> create(ExtractionJobController controller, UUID owner, UUID session, UUID requestId, String url, ExtractionResultProfile profile) {
        var request = new MockHttpServletRequest("POST", profile == ExtractionResultProfile.QUALITY_V2 ? "/api/v2/extraction-jobs" : "/api/v1/extraction-jobs");
        var body = new LinkedHashMap<String, Object>(); body.put("url", url); body.put("clientRequestId", requestId.toString()); body.put("deviceRegistrationId", null);
        request.setContentType("application/json"); request.setContent(JSON.writeValueAsBytes(body));
        return controller.create(request, UsernamePasswordAuthenticationToken.authenticated(RequestPrincipal.user(owner, session), null, List.of()));
    }
    private static AuthorizeDerivedPersistenceUseCase syntheticRights() {
        return new AuthorizeDerivedPersistenceUseCase() {
            public boolean ready() { return true; }
            public DerivedPersistenceAuthorization authorize(Command command) {
                boolean allowed = command.target().normalizedUrl().matches("https://www\\.instagram\\.com/p/Bench(?:Success|Precision|Partial|Empty)/")
                        && command.acquisition().cleanup().status().name().equals("SUCCEEDED")
                        && command.acquisition().access().decision().name().equals("PUBLIC_URL_TRANSIENT_PREVIEW");
                return allowed ? new DerivedPersistenceAuthorization(DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
                        DerivedPersistenceAuthorization.POLICY_VERSION) : DerivedPersistenceAuthorization.notAuthorized();
            }
        };
    }
    private static SourceContextCacheIdentityUseCase identity(SourceContextSnapshot.Extraction metadata) {
        byte[] contract = sha(SourceContextCanonicalizer.framedBytes(List.of("pinpop.source-context.extraction-contract.v1", metadata.modelId(), metadata.profileVersion(),
                metadata.policyVersion(), metadata.promptSha256(), metadata.schemaSha256(), metadata.mapperContractVersion())));
        return caption -> new SourceContextCacheIdentityUseCase.Identity(sha(SourceContextCanonicalizer.framedBytes(List.of("pinpop.source-caption.v1", caption))), contract);
    }
    private static void loopback(URI actual, URI origin) {
        if (!"http".equals(actual.getScheme()) || !"127.0.0.1".equals(actual.getHost()) || actual.getPort() != origin.getPort())
            throw new IllegalArgumentException("synthetic transport refuses non-loopback destination");
    }
    private static Map<String, Object> timingSummary(List<Timing> timings) {
        var groups = new TreeMap<String, List<Long>>();
        for (var timing : timings) groups.computeIfAbsent(timing.profile()+"/"+timing.stage()+"/"+timing.outcome(), ignored -> new ArrayList<>()).add(timing.nanos());
        var result = new LinkedHashMap<String, Object>();
        groups.forEach((key, values) -> { values.sort(Long::compare); result.put(key, Map.of("count", values.size(),
                "p50Millis", values.get((values.size()-1)/2)/1e6, "p95Millis", values.get((int)Math.ceil(values.size()*.95)-1)/1e6)); });
        return result;
    }
    private static String migrationRange() throws java.io.IOException {
        try (var paths = Files.list(Path.of("../infra/postgresql/sql"))) {
            var versions = paths.map(path -> path.getFileName().toString())
                    .filter(name -> name.matches("V[0-9]+__.*\\.sql"))
                    .mapToInt(name -> Integer.parseInt(name.split("__")[0].substring(1)))
                    .sorted().toArray();
            if (versions.length == 0) throw new IllegalStateException("migration inventory is empty");
            return "V" + versions[0] + "..V" + versions[versions.length - 1];
        }
    }
    private static String git(String... args) throws Exception {
        var command = new ArrayList<String>(); command.addAll(List.of("git", "-C", "..")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        if (process.waitFor() != 0) throw new IllegalStateException("source identity unavailable"); return output;
    }
    private static String sourceDigest() throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        for (String file : new TreeSet<>(List.of(git("ls-files", "--cached", "--others", "--exclude-standard", "--", "backend", "infra/postgresql/sql").split("\n")))) {
            hash.update(file.getBytes(java.nio.charset.StandardCharsets.UTF_8)); hash.update((byte)0);
            hash.update(sha(Files.readAllBytes(Path.of("..").resolve(file))));
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    private static byte[] sha(byte[] bytes) { try { return MessageDigest.getInstance("SHA-256").digest(bytes); } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); } }
    private static String digest(byte[] bytes) { return HexFormat.of().formatHex(sha(bytes)); }
    private record Pending(UUID owner, UUID job, ExtractionResultProfile profile, String scenario) { }
    private record OfferedInput(int ordinal, UUID owner, UUID session, UUID request, ExtractionResultProfile profile, String scenario) { }
    private record OfferedResponse(OfferedInput input, long due, long at, org.springframework.http.ResponseEntity<byte[]> response) { }
    private record SourceIdentity(String ref, String digest, boolean dirty) {
        static SourceIdentity capture() throws Exception {
            return new SourceIdentity(git("rev-parse", "HEAD"), sourceDigest(),
                    !git("status", "--porcelain", "--untracked-files=all", "--", "backend", "infra/postgresql/sql").isEmpty());
        }
    }
    private record Terminal(String status, String failure, long elapsed, long committedReadUpperBoundMillis) { }
    private record Timing(String stage, String profile, String outcome, long nanos) { }
}
