package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

/** Private diagnostic projection only. Never changes grants, deadlines or settlement authority. */
final class ComparisonFailureTrace {
    enum Stage { ACQUIRE, AUTHORIZE, RESPONSE, ACTOR_SETTLE, ACQUISITION_SETTLE,
        HTTP_GRANT, HTTP_SEND, HTTP_RESPONSE, HTTP_SETTLE, CHANNEL_SEND, CHANNEL_REQUEST, CHANNEL_RECEIVE, STOP }
    enum Reason { EXCEPTION, JOB_BINDING, INPUT_BINDING, DUPLICATE_CREATE, DOWNSTREAM_NOT_ALLOWED,
        FINISH_BINDING, ACTOR_NOT_SETTLED, DERIVED_BINDING, DUPLICATE_ACQUISITION,
        ACQUISITION_DEADLINE, ACQUISITION_GRANT, INTERRUPTED, CHANNEL_WRITE,
        CHANNEL_REPLY, CHANNEL_TIMEOUT, CHANNEL_READ, STOP_RECEIVED }
    private static final int LIMIT = 64;
    private final Path directory;
    private final Map<String,Object> identity;
    private final ArrayDeque<Map<String,Object>> recent = new ArrayDeque<>();
    private final Set<Integer> failedJobs = new HashSet<>();
    private boolean firstFailure, stopped;
    private long sequence;

    ComparisonFailureTrace(Path directory, String campaign, String role, long generation, String planDigest) {
        this.directory = directory;
        if (!Set.of("api", "worker").contains(role) || generation < 1
                || !planDigest.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("diagnostic identity differs");
        this.identity = Map.of("version", 1, "campaign", UUID.fromString(campaign).toString(),
                "role", role, "generation", generation, "planDigest", planDigest);
    }
    synchronized void step(Stage stage, int job, ComparisonHttpAdmission.Operation operation, Integer status) {
        recent.addLast(event(stage, job, operation, status));
        if (recent.size() > LIMIT) recent.removeFirst();
    }
    synchronized void failure(Stage stage, Reason reason, int job, ComparisonHttpAdmission.Operation operation,
            Integer status, Throwable failure, Map<String,Boolean> state) {
        var result = new LinkedHashMap<String,Object>(identity);
        result.put("failure", event(stage, job, operation, status));
        result.put("reason", reason.name()); result.put("exception", exception(failure));
        result.put("state", Map.copyOf(state)); result.put("recent", List.copyOf(recent));
        String suffix = identity.get("generation") + "-" + identity.get("role") + ".json";
        if (!firstFailure) {
            firstFailure = true;
            write("first-failure-" + suffix, result);
        }
        if (job >= 0 && job < 210 && failedJobs.add(job)) write("job-failure-" + job + "-" + suffix, result);
    }
    synchronized void stop() {
        if (stopped) return;
        stopped = true;
        var result = new LinkedHashMap<String,Object>(identity);
        result.put("event", event(Stage.STOP, -1, null, null));
        result.put("reason", Reason.STOP_RECEIVED.name());
        result.put("failureAlreadyObserved", firstFailure);
        write("stop-" + identity.get("generation") + "-" + identity.get("role") + ".json", result);
    }
    private Map<String,Object> event(Stage stage, int job, ComparisonHttpAdmission.Operation operation, Integer status) {
        var value = new LinkedHashMap<String,Object>();
        value.put("sequence", ++sequence); value.put("at", Instant.now().toEpochMilli());
        value.put("monotonicNanos", System.nanoTime()); value.put("stage", stage.name());
        value.put("jobSeq", job >= 0 && job < 210 ? job : null);
        value.put("operation", operation == null ? null : operation.name());
        value.put("status", status != null && status >= 100 && status <= 599 ? status : null);
        return value;
    }
    static Map<String,Object> exception(Throwable failure) {
        var causes = new ArrayList<String>(); var suppressed = new ArrayList<List<String>>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var current = failure; current != null && causes.size() < 8 && seen.add(current); current = current.getCause()) {
            causes.add(type(current));
            for (var secondary : current.getSuppressed()) {
                if (suppressed.size() >= 4) break;
                var chain = new ArrayList<String>();
                for (var item = secondary; item != null && chain.size() < 4 && seen.add(item); item = item.getCause()) chain.add(type(item));
                suppressed.add(List.copyOf(chain));
            }
        }
        return Map.of("causes", List.copyOf(causes), "suppressed", List.copyOf(suppressed));
    }
    private static String type(Throwable failure) {
        String name = failure.getClass().getName();
        return name.length() <= 200 && name.matches("[A-Za-z0-9_.$]+") ? name : "OTHER";
    }
    private void write(String name, Object result) {
        try { ComparisonRuntimeObservations.write(directory.resolve(name), result, false); }
        catch (Exception unavailable) { /* A diagnostic write must not replace the actual failure. */ }
    }
}
