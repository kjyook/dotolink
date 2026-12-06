package com.pinpop.petcompanion;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.service.ModelInferenceReadinessService;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.modelinference.infrastructure.gemini.JdkGeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Synthetic Gemini endpoint on 127.0.0.1 behind the real {@link StructuredPromptService}, Gemini envelope, schema
 * validator and provider coordinator. No credential and no external provider are used.
 */
public final class PetModelLoopback implements AutoCloseable {
    public static final JsonMapper JSON = JsonMapper.builder().build();

    /** Body size of the default realistic synthetic envelope, close to the 857 bytes observed from Gemini. */
    public static final int REALISTIC_ENVELOPE_BYTES = 1_200;

    /**
     * One synthetic provider reply. {@code envelopeBytes} is the approximate HTTP body size of the Gemini envelope around
     * the model text (padded through a synthetic base64 {@code thoughtSignature}).
     */
    public record Reply(int status, String modelText, Duration delay, int envelopeBytes) {
        public static Reply model(String json) { return new Reply(200, json, Duration.ZERO, REALISTIC_ENVELOPE_BYTES); }
        public static Reply status(int status) { return new Reply(status, null, Duration.ZERO, 0); }
        public static Reply slow(String json, Duration delay) { return new Reply(200, json, delay, REALISTIC_ENVELOPE_BYTES); }
        public static Reply sized(String json, int envelopeBytes) { return new Reply(200, json, Duration.ZERO, envelopeBytes); }
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpClient client = HttpClient.newHttpClient();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final List<Integer> responseBytes = new CopyOnWriteArrayList<>();
    private volatile Supplier<Reply> reply = () -> Reply.model(answer("UNKNOWN", "NONE", "NONE", false, null, "NONE", "NONE"));
    public final BoundedProviderConcurrencyCoordinator coordinator =
        new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { });
    public final RunStructuredPromptUseCase prompts;
    public final CheckModelInferenceReadinessUseCase readiness;
    private final URI base;

    public PetModelLoopback() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
                var next = reply.get();
                if (!next.delay().isZero()) Thread.sleep(next.delay());
                byte[] body = (next.modelText() == null ? "{}" : envelope(next.modelText(), next.envelopeBytes())).getBytes(StandardCharsets.UTF_8);
                responseBytes.add(body.length);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(next.status(), body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException closed) {
                // The caller gave up at its deadline.
            }
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        readiness = new ModelInferenceReadinessService(() -> new ModelProviderResolution.Resolved(
            new ModelProviderSnapshot("synthetic-credential", base, Duration.ofSeconds(15))));
        prompts = new StructuredPromptService(Optional.of(new GeminiModelTransport(new GeminiExchange(new JdkGeminiHttpTransport(client)),
            new NetworkntModelOutputSchemaValidator(), JsonMapper.builder().build())), coordinator, System::nanoTime);
    }

    /** The loopback origin, usable as {@code pinpop.modelinference.gemini.base-uri} for a real Spring composition. */
    public URI baseUri() { return base; }

    public PetModelLoopback reply(Supplier<Reply> next) { this.reply = next; return this; }

    public PetModelLoopback reply(Reply next) { return reply(() -> next); }

    public List<JsonNode> requests() { return List.copyOf(requests); }

    /** HTTP body sizes the synthetic provider sent, in order. */
    public List<Integer> responseBytes() { return List.copyOf(responseBytes); }

    public ModelInferenceSession session() {
        return ((ModelInferenceReadiness.Ready) readiness.check()).session();
    }

    public ProviderConcurrencyCoordinator coordinator() { return coordinator; }

    /** The exact single user text part the provider received. */
    public static String userText(JsonNode request) {
        return request.get("contents").get(0).get("parts").get(0).get("text").stringValue();
    }

    public static String answer(String intent, String time, String category, boolean nearby, String regionText, String period, String visit) {
        var map = new java.util.LinkedHashMap<String, Object>();
        map.put("intent", intent);
        map.put("time", time);
        map.put("category", category);
        map.put("nearby", nearby);
        map.put("regionText", regionText);
        map.put("period", period);
        map.put("visit", visit);
        return JSON.writeValueAsString(map);
    }

    /**
     * A Gemini {@code generateContent} envelope shaped like a real thinking-model reply: a {@code thoughtSignature} next
     * to the text part, role and index, detailed {@code usageMetadata}, {@code modelVersion} and {@code responseId}. All
     * values are synthetic; the signature is padded with base64 so the body is about {@code targetBytes}.
     */
    static String envelope(String text, int targetBytes) {
        String base = envelopeWith(text, "AAAA");
        int pad = Math.max(0, targetBytes - base.getBytes(StandardCharsets.UTF_8).length) / 4 * 4;
        return envelopeWith(text, "AAAA" + "QUJD".repeat(pad / 4));
    }

    private static String envelopeWith(String text, String signature) {
        var part = new java.util.LinkedHashMap<String, Object>();
        part.put("text", text);
        part.put("thoughtSignature", signature);
        var candidate = new java.util.LinkedHashMap<String, Object>();
        candidate.put("content", Map.of("parts", List.of(part), "role", "model"));
        candidate.put("finishReason", "STOP");
        candidate.put("index", 0);
        var usage = new java.util.LinkedHashMap<String, Object>();
        usage.put("promptTokenCount", 412);
        usage.put("candidatesTokenCount", 38);
        usage.put("totalTokenCount", 571);
        usage.put("promptTokensDetails", List.of(Map.of("modality", "TEXT", "tokenCount", 412)));
        usage.put("thoughtsTokenCount", 121);
        var root = new java.util.LinkedHashMap<String, Object>();
        root.put("candidates", List.of(candidate));
        root.put("usageMetadata", usage);
        root.put("modelVersion", "gemini-3.5-flash-lite");
        root.put("responseId", "c3ludGhldGljLXBldC1yZXBseQ");
        return JSON.writeValueAsString(root);
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
        client.close();
        coordinator.close();
    }
}
