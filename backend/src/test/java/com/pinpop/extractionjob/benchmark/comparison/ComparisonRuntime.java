package com.pinpop.extractionjob.benchmark.comparison;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProtocolV3;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Two reviewed direct JVMs. There is no standalone live mode without the private supervisor pipe. */
public final class ComparisonRuntime {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static void main(String[] args) {
        PrintStream diagnostic = System.err;
        // Secret-bearing framework exceptions/configuration never reach process output.
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        int exit = 1;
        try {
            if (args.length != 1 || !Set.of("api", "worker").contains(args[0])
                    || !"true".equals(System.getProperty("jdk.httpclient.disableRetryConnect"))
                    || !"1".equals(System.getProperty("jdk.httpclient.redirects.retrylimit"))) throw new IOException("pilot JVM binding differs");
            try (var channel = ComparisonChannel.inherited(args[0])) { execute(args[0], channel, context -> { }); }
            exit = 0;
        } catch (Throwable unavailable) {
            // Static class/line locations only; never exception messages or binding values.
            for (Throwable cause = unavailable; cause != null; cause = cause.getCause()) {
                diagnostic.println("pilot runtime failure type: " + cause.getClass().getName());
                Arrays.stream(cause.getStackTrace()).limit(3).forEach(frame -> diagnostic.println(frame.toString()));
            }
        }
        System.exit(exit);
    }

    public static void execute(String role, ComparisonChannel channel,
            java.util.function.Consumer<ConfigurableApplicationContext> fixtureInitializer) throws Exception {
        boolean worker = role.equals("worker"); JsonNode binding = channel.binding();
        ComparisonInvocation invocations = worker ? new ComparisonInvocation() : null;
        var settings = new ComparisonRuntimeSettings(binding); var targets = settings.targets();
        byte[] planBytes=privateBytes(Path.of(targets.path("planPath").asText()),1024*1024);
        ComparisonRuntimeSettings.require(sha(planBytes).equals(targets.path("planSha256").asText()));JsonNode plan=JSON.readTree(planBytes);
        ComparisonRuntimeSettings.require(plan.path("version").asInt()==3&&sha(JSON.writeValueAsBytes(plan)).equals(binding.path("planDigest").asText()));
        JsonNode manifest = manifest(binding.path("manifest"));
        var campaign = UUID.fromString(targets.path("campaign").asText());
        try (var observations = new ComparisonRuntimeObservations(Path.of(targets.path("proofDirectory").asText()), campaign.toString(), role, binding.path("generation").asLong())) {
        var trace=new ComparisonFailureTrace(Path.of(targets.path("proofDirectory").asText()),campaign.toString(),role,
                binding.path("generation").asLong(),binding.path("planDigest").asText());
        channel.diagnostics(trace);
        var signals = new AtomicReference<ComparisonJobSignals>();
        var composition = new AtomicReference<ComparisonComposition>();
        var contextRef = new AtomicReference<ConfigurableApplicationContext>();
        var directory = new ComparisonDirectory(campaign, settings.owners(), plan, () -> contextRef.get().getBean(JdbcClient.class));
        var inputs = new ArrayList<ComparisonAcquisitionPolicy.Input>();
        for (var row : directory.rows()) {
            JsonNode input = manifest.path(row.sourceIndex());
            ComparisonRuntimeSettings.require(!input.isMissingNode() && !input.path("rightsReference").asText().isBlank());
            inputs.add(new ComparisonAcquisitionPolicy.Input(input.path("url").asText(), true,
                    Instant.parse(input.path("rightsExpiresAt").asText())));
        }
        ComparisonAcquisitionPolicy policy = worker ? new ComparisonAcquisitionPolicy(
                new ComparisonEndpointPolicy(settings.providerKeys(), settings.build(), settings.cap(), SourceContextProtocolV3.MODEL),
                settings.billing(), settings.cap(), channel::send, channel::request,
                () -> Objects.requireNonNull(signals.get()).activeSequence(), inputs, Clock.systemUTC(),Path.of(targets.path("proofDirectory").asText()),trace) : null;
        ComparisonProviderTransports transports = worker ? new ComparisonProviderTransports(new ComparisonHttpAdmission(
                channel::request, channel::send, () -> signals.get().activeSequence(), () -> signals.get().nextOperation(),
                channel::stopping, invocations,trace), policy) : null;
        var application = new SpringApplication(PinpopBackendApplication.class);
        application.setAdditionalProfiles(role); application.setLogStartupInfo(false);
        var properties = settings.properties(worker);
        application.addInitializers(context -> {
            contextRef.set(context);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("private-pilot-binding", properties));
            fixtureInitializer.accept(context);
            var hooks = new ComparisonComposition(worker,context.getBeanFactory(),directory,channel,signals,policy,transports,observations,invocations,settings);
            com.pinpop.extractionjob.bootstrap.CapacityComparisonRuntimeComposition.install(context,hooks);composition.set(hooks);
        });
        try (var context = application.run()) {
            composition.get().verifyReady();
            if(worker){
                boolean cacheReady=context.getBean(com.pinpop.placeresolution.application.port.in.CheckSourceContextCacheReadinessUseCase.class).ready();
                ComparisonRuntimeObservations.write(Path.of(targets.path("proofDirectory").asText()).resolve("source-readiness-"+binding.path("generation").asLong()+".json"),Map.of("version",3,"sourceContextCacheReady",cacheReady),false);
                ComparisonRuntimeSettings.require(cacheReady);
            }
            var quotaPolicy = context.getBean(com.pinpop.paidadmission.domain.PaidAdmissionPolicy.class);
            ComparisonRuntimeSettings.require(quotaPolicy.enabled() && quotaPolicy.apifyHourlyLimit() == 100
                    && quotaPolicy.geminiHourlyLimit() == 100 && quotaPolicy.kakaoHourlyLimit() == 1000);
            int port = ComparisonRuntimeSettings.port(targets, worker ? "workerPort" : "apiPort");
            try (var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build()) {
                var health = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health/readiness"))
                        .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.discarding());
                ComparisonRuntimeSettings.require(health.statusCode() == 200);
                if (!worker) {
                    ComparisonNativeSessions.initialize(context, client, port, settings.owners(), binding.path("sessions"));
                    // Fresh queues can be ready before management publishes its first counters.
                    // Stay inside the parent's unchanged 60-second startup bound, before HELLO/offers.
                    ComparisonRabbitReadiness.await(client, targets.path("rabbit"), Duration.ofSeconds(8));
                }
            }
            ComparisonRuntimeSettings.require(invocations==null||invocations.databaseTasks()==0);
            if(worker)ComparisonRabbitReadiness.physicalIdentity(context,targets.path("rabbit"));
            observations.start(); channel.start();
            while (!channel.stopping() && !observations.failed() && (signals.get() == null || !signals.get().failed())) Thread.sleep(20);
            // Spring closes the real listener/publishers/transports. Parent retains the
            // cleanup deadline and can TERM/KILL the complete process group if needed.
            if (channel.failed() || observations.failed() || signals.get() != null && signals.get().failed()) throw new IOException("pilot job event failed");
        }
        ComparisonRuntimeSettings.require(invocations==null||!invocations.failed()&&invocations.databaseTasks()==0);
        }
    }
    private static JsonNode manifest(JsonNode identity) throws Exception {
        Path path = Path.of(identity.path("path").asText());
        byte[] bytes = privateBytes(path, 1024 * 1024);
        ComparisonRuntimeSettings.require(sha(bytes).equals(identity.path("sha256").asText()));
        JsonNode result = JSON.readTree(bytes);
        ComparisonRuntimeSettings.require(result.isArray()
                && result.size() == identity.path("count").asInt()); return result;
    }
    static byte[] privateBytes(Path path, int limit) throws IOException {
        ComparisonRuntimeSettings.require(path.isAbsolute() && path.toRealPath().equals(path));
        var owner = path.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name"));
        var file = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var directory = Files.readAttributes(path.getParent(), PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        ComparisonRuntimeSettings.require(file.isRegularFile() && file.owner().equals(owner) && file.size() <= limit
                && file.permissions().equals(PosixFilePermissions.fromString("rw-------")) && directory.isDirectory()
                && directory.owner().equals(owner) && directory.permissions().equals(PosixFilePermissions.fromString("rwx------")));
        return Files.readAllBytes(path);
    }
    static String sha(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException unavailable){throw new IllegalStateException("SHA-256 unavailable");}
    }
    private ComparisonRuntime() { }
}
