package com.pinpop.extractionjob.benchmark;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;

import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** Prebound rows work even when the Worker claims before the loader receives HTTP 202. */
final class PaidPilotDirectory {
    record Row(int sequence, UUID owner, UUID clientRequest, ExtractionResultProfile profile, int sourceIndex) {
        @Override public String toString() { return "PilotRow[redacted]"; }
    }
    record Key(UUID owner, UUID request) { }
    record Terminal(String status, String failureCode, long processingFence, boolean leaseCleared) { }
    private final Map<Key, Row> rows;
    private final Supplier<JdbcClient> database;
    private final List<Row> ordered;
    PaidPilotDirectory(UUID campaign, List<UUID> owners, JsonNode plan, Supplier<JdbcClient> database) {
        if (owners.size() != 12 || new HashSet<>(owners).size() != 12 || plan.path("version").asInt() != 2
                || !plan.path("jobs").isArray() || plan.path("jobs").isEmpty() || plan.path("jobs").size() > 500)
            throw invalid();
        this.database = database; var entries = new LinkedHashMap<Key, Row>(); var list = new ArrayList<Row>();
        for (JsonNode job : plan.path("jobs")) {
            int sequence = list.size(), slot = job.path("ownerSlot").asInt(-1), source = job.path("index").asInt(-1);
            if (slot < 0 || slot >= owners.size() || source < 0) throw invalid();
            var row = new Row(sequence, owners.get(slot), clientRequest(campaign, sequence),
                    ExtractionResultProfile.valueOf(job.path("resultProfile").asText()), source);
            if (entries.put(new Key(row.owner(), row.clientRequest()), row) != null) throw invalid();
            list.add(row);
        }
        rows = Map.copyOf(entries); ordered = List.copyOf(list);
    }
    List<Row> rows() { return ordered; }
    static UUID clientRequest(UUID campaign, int sequence) {
        if (sequence < 0 || sequence >= 500) throw invalid();
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                    ("pinpop-w1-client-request-v1:" + campaign + ":" + sequence).getBytes(StandardCharsets.UTF_8));
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x40); hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            var bytes = ByteBuffer.wrap(hash); return new UUID(bytes.getLong(), bytes.getLong());
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
    PaidPilotJobSignals.Identity worker(UUID id) {
        var result = lookup(id); var row = result.row();
        return new PaidPilotJobSignals.Identity(row.sequence(), row.owner(), row.profile());
    }
    PaidPilotResultSignals.Identity result(UUID id) {
        var result = lookup(id); var row = result.row();
        return new PaidPilotResultSignals.Identity(row.sequence(), row.owner(), row.profile(), result.eligible());
    }
    Terminal terminal(UUID id) {
        return database.get().sql("""
            select status, failure_code, processing_fence, lease_token
            from pinpop.extraction_jobs where id = :id
            """).param("id", id).query((rs, number) -> {
                String status = rs.getString("status"), failure = rs.getString("failure_code");
                if (!Set.of("READY", "NO_CANDIDATE", "FAILED").contains(status)
                        || failure != null && !validFailure(failure)
                        || rs.getLong("processing_fence") < 0) throw invalid();
                return new Terminal(status, failure, rs.getLong("processing_fence"),
                        rs.getObject("lease_token") == null);
            }).optional().orElseThrow(PaidPilotDirectory::invalid);
    }
    private static boolean validFailure(String code) {
        try { com.pinpop.extractionjob.domain.ExtractionJobFailureCode.valueOf(code); return true; }
        catch (IllegalArgumentException invalid) { return false; }
    }
    private record Lookup(Row row, boolean eligible) { }
    private Lookup lookup(UUID id) {
        return database.get().sql("""
            select owner_id, client_request_id, result_profile,
              (status = 'READY' and candidate_count between 1 and 50 and completed_at is not null
               and retention_revoked_at is null and expires_at > transaction_timestamp()) as eligible
            from pinpop.extraction_jobs where id = :id
            """).param("id", id).query((rs, number) -> {
                Row row = rows.get(new Key(rs.getObject("owner_id", UUID.class), rs.getObject("client_request_id", UUID.class)));
                if (row == null || !row.profile().name().equals(rs.getString("result_profile"))) throw invalid();
                return new Lookup(row, rs.getBoolean("eligible"));
            }).optional().orElseThrow(PaidPilotDirectory::invalid);
    }
    private static IllegalStateException invalid() { return new IllegalStateException("pilot row binding differs"); }
    @Override public String toString() { return "PaidPilotDirectory[redacted]"; }
}
