package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerCause;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerPhase;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import org.springframework.dao.DataAccessException;
import tools.jackson.databind.ObjectMapper;

/** Private bounded, content-free observations. Missing checkpoints stay unobserved. */
final class ComparisonDetailedDiagnostics {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path destination;
    private final String planSha256;
    private final long generation;
    private final int plannedRows;
    private final TreeMap<Integer, Row> rows = new TreeMap<>();
    private boolean failed;
    private long revision;

    private static final class Row {
        final int sequence;
        final ExtractionResultProfile profile;
        WorkerFailure reason;
        WorkerPhase phase;
        WorkerCause cause;
        String lastObservedProvider;
        String complete, completeThrow, failAfterThrow, run, terminal, failureCode;
        Map<String,Object> completeDatabase;
        int failAfterCalls;
        Boolean afterCommit, quiescent;
        Integer lastOpSeq;
        Map<String,Map<String,Object>> stageAdmission;
        Row(int sequence, ExtractionResultProfile profile) { this.sequence = sequence; this.profile = profile; }
        Map<String, Object> fields() {
            var first = new LinkedHashMap<String, Object>();
            first.put("reason", reason == null ? null : reason.name());
            first.put("phase", phase == null ? null : phase.name());
            first.put("cause", cause == null ? null : cause.name());
            first.put("lastObservedProvider", lastObservedProvider);
            var result = new LinkedHashMap<String, Object>();
            result.put("jobSeq", sequence); result.put("profile", profile.name());
            result.put("executeObserved", true); result.put("firstFailure", first);
            result.put("complete", complete); result.put("completeThrow", completeThrow);
            result.put("completeDatabase",completeDatabase);
            result.put("failAfterDispatchCalls", failAfterCalls); result.put("failAfterDispatchThrow", failAfterThrow);
            result.put("run", run); result.put("terminal", terminal); result.put("failureCode", failureCode);
            result.put("afterCommitObserved", afterCommit); result.put("quiescent", quiescent);
            result.put("lastOpSeq", lastOpSeq);
            result.put("stageAdmission",stageAdmission);
            return result;
        }
    }

    ComparisonDetailedDiagnostics(Path directory, long generation, String planSha256, int plannedRows) {
        if (generation < 1 || !planSha256.matches("[0-9a-f]{64}") || plannedRows < 1 || plannedRows > 500)
            throw new IllegalArgumentException("invalid pilot detail binding");
        this.destination = directory.resolve("worker-diagnostics-" + generation + ".json");
        this.generation = generation; this.planSha256 = planSha256; this.plannedRows = plannedRows;
        publish(false);
        if (failed) throw new IllegalStateException("pilot detail diagnostics unavailable");
    }

    synchronized boolean failed() { return failed; }

    synchronized void execute(int sequence, ExtractionResultProfile profile) {
        if (invalid(sequence) || profile == null || rows.putIfAbsent(sequence, new Row(sequence, profile)) != null) {
            failed = true; return;
        }
        publish(true);
    }

    synchronized void failure(int sequence, WorkerFailure reason, WorkerPhase phase, WorkerCause cause,
            String lastObservedProvider) {
        Row row = row(sequence);
        if (row == null || row.reason != null || reason == null || phase == null || cause == null
                || lastObservedProvider != null && !java.util.Set.of("apify", "gemini", "naver-local", "tavily").contains(lastObservedProvider)) {
            failed = true; return;
        }
        row.reason = reason; row.phase = phase; row.cause = cause;
        row.lastObservedProvider = lastObservedProvider; publish(true);
    }

    synchronized void complete(int sequence, Boolean accepted, Throwable thrown) {
        Row row = row(sequence); if (row == null || row.complete != null) { failed = true; return; }
        row.complete = thrown == null ? Boolean.TRUE.equals(accepted) ? "RETURN_TRUE" : "RETURN_FALSE" : "THREW";
        row.completeThrow = thrown == null ? null : family(thrown);
        row.completeDatabase = thrown == null ? null : databaseFailure(thrown); publish(true);
    }

    synchronized void failAfterDispatch(int sequence, Throwable thrown) {
        Row row = row(sequence); if (row == null || row.failAfterCalls >= 3) { failed = true; return; }
        row.failAfterCalls++;
        if (thrown != null && row.failAfterThrow == null) row.failAfterThrow = family(thrown);
        publish(true);
    }

    synchronized void terminal(int sequence, String status, String failureCode) {
        Row row = row(sequence);
        if (row == null || row.afterCommit != null || !java.util.Set.of("READY", "NO_CANDIDATE", "FAILED", "EXPIRED", "CANCELLED").contains(status)) {
            failed = true; return;
        }
        row.afterCommit = true; row.terminal = status; row.failureCode = failureCode; publish(true);
    }

    synchronized void run(int sequence, String disposition) {
        Row row = row(sequence);
        if (row == null || row.run != null || !java.util.Set.of("ACK", "NACK_REQUEUE", "REJECT_NO_REQUEUE").contains(disposition)) {
            failed = true; return;
        }
        row.run = disposition; publish(true);
    }

    synchronized void quiescent(int sequence, int lastOpSeq, Map<String,Map<String,Object>> stageAdmission) {
        Row row = row(sequence);
        if (row == null || row.quiescent != null || lastOpSeq < 0) { failed = true; return; }
        row.quiescent = true; row.lastOpSeq = lastOpSeq; row.stageAdmission=Map.copyOf(stageAdmission); publish(true);
    }

    private Row row(int sequence) { return invalid(sequence) ? null : rows.get(sequence); }
    private boolean invalid(int sequence) { return sequence < 0 || sequence >= plannedRows; }
    private static String family(Throwable failure) {
        return failure instanceof DataAccessException ? "DATA_ACCESS_FAMILY" : "OTHER_RUNTIME";
    }

    /** Structured server metadata only: never SQLException messages, detail, values or SQL text. */
    static Map<String,Object> databaseFailure(Throwable thrown) {
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable,Boolean>());
        for (Throwable next=thrown;next!=null&&seen.size()<16&&seen.add(next);next=next.getCause()) {
            if (!(next instanceof java.sql.SQLException sql)) continue;
            var result=new LinkedHashMap<String,Object>();
            String state=sql.getSQLState();
            result.put("sqlState",state!=null&&state.matches("[0-9A-Z]{5}")?state:null);
            String constraint=null;
            try {
                Object server=sql.getClass().getMethod("getServerErrorMessage").invoke(sql);
                if(server!=null) {
                    Object value=server.getClass().getMethod("getConstraint").invoke(server);
                    if(value instanceof String name&&name.matches("[a-z][a-z0-9_]{0,127}")) constraint=name;
                }
            } catch (ReflectiveOperationException ignored) { /* Missing structured metadata stays null. */ }
            result.put("constraint",constraint);return result;
        }
        return null;
    }

    private void publish(boolean replace) {
        if (failed) return;
        try {
            var items = new ArrayList<Map<String, Object>>();
            for (Row row : rows.values()) {
                Map<String, Object> fields = row.fields();
                if (JSON.writeValueAsBytes(fields).length > 2048) throw new IllegalStateException("pilot detail row too large");
                items.add(fields);
            }
            var document = new LinkedHashMap<String, Object>();
            document.put("version", 1); document.put("generation", generation);
            document.put("planSha256", planSha256); document.put("plannedRows", plannedRows);
            document.put("revision", ++revision); document.put("coverage", "observed-only");
            document.put("rows", items);
            if (JSON.writeValueAsBytes(document).length > 1_048_576) throw new IllegalStateException("pilot detail file too large");
            ComparisonRuntimeObservations.write(destination, document, replace);
        } catch (Exception unavailable) { failed = true; }
    }
}
