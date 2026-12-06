package com.pinpop.extractionjob.benchmark.comparison;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Private, bounded supervisor IPC. Never a public API or a provider transport. */
public final class ComparisonChannel implements AutoCloseable {
    private static final int FRAME_LIMIT = 16 * 1024;
    private static final String SETTLED_FAILURE_POLICY = "naver-parallel-comparison-v3";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DataInputStream input;
    private final DataOutputStream output;
    private final JsonNode binding;
    private final String nonce;
    private final long generation;
    private long received = 1, sent;
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicBoolean failed = new AtomicBoolean();
    private ComparisonFailureTrace trace;
    private record Waiting(CompletableFuture<JsonNode> future, boolean cleanup) { }
    private static final class StoppedBeforeGrant extends IOException { }
    private final Map<String, Waiting> replies = new ConcurrentHashMap<>();

    /** Requires the reviewed JVM flag --add-opens=java.base/java.io=ALL-UNNAMED. */
    public static ComparisonChannel inherited(String role) throws Exception {
        return new ComparisonChannel(new FileInputStream(descriptor(3)), new FileOutputStream(descriptor(4)), role);
    }

    private static FileDescriptor descriptor(int number) throws Exception {
        var descriptor = new FileDescriptor();
        var field = FileDescriptor.class.getDeclaredField("fd");
        field.setAccessible(true); field.setInt(descriptor, number); return descriptor;
    }

    ComparisonChannel(InputStream input, OutputStream output, String role) throws IOException {
        this.input = new DataInputStream(input); this.output = new DataOutputStream(output);
        this.binding = readFrame(this.input);
        exact(this.binding, "type", "nonce", "generation", "sequence", "candidate", "planDigest", "role",
                "manifest", "targets", "sessions", "providers", "failurePolicy", "comparison", "arm");
        require(SETTLED_FAILURE_POLICY.equals(this.binding.path("failurePolicy").asText()), "invalid comparison policy");
        require("BIND".equals(this.binding.path("type").asText())
                && role.equals(this.binding.path("role").asText())
                && Set.of("api", "worker").contains(role)
                && this.binding.path("candidate").asText().matches("[0-9a-f]{40}")
                && this.binding.path("planDigest").asText().matches("[0-9a-f]{64}")
                && this.binding.path("sequence").asLong() == 1, "invalid pilot binding");
        this.nonce = this.binding.path("nonce").asText();
        this.generation = this.binding.path("generation").asLong();
        require(!this.nonce.isBlank() && this.generation > 0, "invalid pilot session");
    }

    JsonNode binding() { return this.binding; }
    boolean settledFailurePolicy() { return this.binding.has("failurePolicy"); }
    boolean stopping() { return this.stopping.get(); }
    boolean failed() { return this.failed.get(); }
    void diagnostics(ComparisonFailureTrace trace) {
        if (this.trace != null) throw new IllegalStateException("diagnostic already bound");
        this.trace = Objects.requireNonNull(trace);
    }

    void start() throws IOException {
        var hello = new LinkedHashMap<String, Object>();
        hello.put("candidate", this.binding.path("candidate").asText());
        hello.put("planDigest", this.binding.path("planDigest").asText());
        hello.put("role", this.binding.path("role").asText());
        if (settledFailurePolicy()) hello.put("failurePolicy", SETTLED_FAILURE_POLICY);
        send("HELLO", hello);
        Thread.ofPlatform().daemon().name("paid-pilot-private-ipc").start(() -> {
            try { while (!this.failed.get()) receive(readFrame(this.input)); }
            catch (Exception failure) {
                if(!failed()&&!stopping())diagnostic(ComparisonFailureTrace.Stage.CHANNEL_RECEIVE,
                    ComparisonFailureTrace.Reason.CHANNEL_READ,-1,failure);
                fail();
            }
        });
    }

    synchronized void send(String type, Map<String, ?> fields) throws IOException {
        require(!this.failed.get(), "pilot channel closed");
        var value = new LinkedHashMap<String, Object>();
        value.put("type", type); value.put("nonce", this.nonce); value.put("generation", this.generation);
        value.put("sequence", ++this.sent); value.putAll(fields);
        try { writeFrame(this.output, value); }
        catch (IOException | RuntimeException failure) {
            diagnostic(ComparisonFailureTrace.Stage.CHANNEL_SEND,ComparisonFailureTrace.Reason.CHANNEL_WRITE,job(fields),failure);
            fail(); throw new IOException("pilot send failed",failure);
        }
    }

    JsonNode request(String type, Map<String, ?> fields, String key, Duration timeout, boolean cleanup)
            throws IOException, InterruptedException {
        require(cleanup || !stopping(), "pilot workload stopped");
        var reply = new CompletableFuture<JsonNode>();
        var waiting = new Waiting(reply, cleanup);
        require(this.replies.putIfAbsent(key, waiting) == null, "duplicate pilot operation");
        try {
            if (!cleanup && stopping()) throw new StoppedBeforeGrant();
            send(type, fields);
            return reply.get(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof StoppedBeforeGrant) throw new IOException("pilot workload stopped before grant",failure.getCause());
            diagnostic(ComparisonFailureTrace.Stage.CHANNEL_REQUEST,ComparisonFailureTrace.Reason.CHANNEL_REPLY,job(fields),failure);
            fail(); throw new IOException("pilot grant unconfirmed",failure.getCause());
        } catch (TimeoutException failure) {
            diagnostic(ComparisonFailureTrace.Stage.CHANNEL_REQUEST,ComparisonFailureTrace.Reason.CHANNEL_TIMEOUT,job(fields),failure);
            fail(); throw new IOException("pilot grant unconfirmed",failure);
        } finally { this.replies.remove(key, waiting); }
    }

    private void receive(JsonNode message) throws IOException {
        String type = message.path("type").asText();
        var fields = new ArrayList<>(List.of("type", "nonce", "generation", "sequence"));
        if (type.equals("GRANT")) fields.addAll(List.of("jobSeq", "opSeq", "opId", "holdId", "bindingGeneration", "remainingMs"));
        else if (type.equals("ACQUISITION_GRANT")) fields.addAll(List.of("jobSeq", "allowed", "bindingGeneration"));
        else require(type.equals("STOP"), "unknown parent message");
        exact(message, fields.toArray(String[]::new));
        require(this.nonce.equals(message.path("nonce").asText())
                && message.path("generation").asLong() == this.generation
                && message.path("sequence").asLong() == this.received + 1, "pilot session mismatch");
        this.received++;
        if (type.equals("STOP")) {
            this.stopping.set(true);
            this.replies.values().stream().filter(waiting -> !waiting.cleanup())
                    .forEach(waiting -> waiting.future().completeExceptionally(new StoppedBeforeGrant()));
            if(trace!=null)trace.stop();
            return;
        }
        require(message.path("bindingGeneration").asLong() == this.generation, "stale provider binding");
        String key = type.equals("GRANT") ? "http/" + message.path("jobSeq").asInt() + "/" + message.path("opSeq").asInt()
                : "acquisition/" + message.path("jobSeq").asInt();
        var waiting = this.replies.get(key);
        require(waiting != null && !waiting.future().isDone(), "unsolicited pilot grant");
        if (type.equals("GRANT")) require(message.path("remainingMs").isIntegralNumber()
                && message.path("remainingMs").asLong() > 0 && message.path("opId").isString(), "invalid HTTP grant");
        else require(message.path("allowed").isBoolean(), "invalid acquisition grant");
        waiting.future().complete(message);
    }

    private void fail() {
        this.failed.set(true); this.stopping.set(true);
        this.replies.values().forEach(waiting -> waiting.future().completeExceptionally(new IOException("pilot channel unavailable")));
    }
    private void diagnostic(ComparisonFailureTrace.Stage stage,ComparisonFailureTrace.Reason reason,int job,Throwable failure) {
        if(trace!=null)trace.failure(stage,reason,job,null,null,failure,Map.of("stopping",stopping(),"failed",failed()));
    }
    private static int job(Map<String,?> fields){return fields.get("jobSeq") instanceof Integer number?number:-1;}

    static JsonNode readFrame(DataInputStream input) throws IOException {
        int size = input.readInt(); require(size > 0 && size <= FRAME_LIMIT, "invalid pilot frame length");
        byte[] bytes = input.readNBytes(size); require(bytes.length == size, "truncated pilot frame");
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode node = JSON.readTree(text); require(node != null && node.isObject(), "invalid pilot frame"); return node;
        } catch (RuntimeException failure) { throw new IOException("invalid pilot frame"); }
    }

    static void writeFrame(DataOutputStream output, Map<String, ?> value) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(value);
        require(bytes.length > 0 && bytes.length <= FRAME_LIMIT, "pilot frame exceeds limit");
        output.writeInt(bytes.length); output.write(bytes); output.flush();
    }

    private static void exact(JsonNode node, String... fields) throws IOException {
        var actual = new HashSet<String>(); node.properties().forEach(entry -> actual.add(entry.getKey()));
        require(actual.equals(Set.of(fields)), "invalid pilot message fields");
    }
    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }
    @Override public void close() throws IOException { fail(); this.input.close(); this.output.close(); }
    @Override public String toString() { return "ComparisonChannel[redacted]"; }
}
