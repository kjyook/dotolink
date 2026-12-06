package com.pinpop.extractionjob.infrastructure.persistence;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.security.MessageDigest;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.CanonicalSlotFrame;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
/** Bounded quote-free quality envelope. Never persist the synchronous response or source Caption. */
final class QualityResultEnvelopeCodec {
    static final int CAP = 131072;
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    record Envelope(String schemaVersion, String profile, ExtractionJobWorkerStore.QualityData quality,
            String sourceContentSha256, String extractionContractSha256, String extractionOutputSha256, String providerObservedAt) {
        @Override public String toString() { return "QualityEnvelope[redacted]"; }
    }
    static byte[] encode(ExtractionJobWorkerStore.Completion value, Instant observed) {
        var ref = value.snapshotIdentity();
        return bytes(new Envelope("extraction-job-result-envelope.v3", "QUALITY_V2", value.quality(),
                ref == null ? null : HexFormat.of().formatHex(ref.sourceContentSha256()),
                ref == null ? null : HexFormat.of().formatHex(ref.extractionContractSha256()),
                ref == null ? null : HexFormat.of().formatHex(ref.extractionOutputSha256()), observed.toString()));
    }
    static Envelope decode(byte[] bytes) {
        if (bytes.length > CAP) throw new IllegalArgumentException("quality result size");
        var tree = JSON.readTree(bytes);
        String version = version(tree.path("schemaVersion").asString());
        boolean legacy = version.equals("v2");
        if (legacy) for (var place : tree.path("quality").path("selection").path("places")) {
            if (!(place instanceof ObjectNode row) || row.has("sourceInformation"))
                throw new IllegalArgumentException("legacy quality row shape");
            row.putNull("sourceInformation");
        }
        var value = JSON.treeToValue(tree, Envelope.class);
        var canonical = JSON.valueToTree(value);
        if (legacy) for (var place : canonical.path("quality").path("selection").path("places"))
            ((ObjectNode) place).remove("sourceInformation");
        if (!"QUALITY_V2".equals(value.profile()) || !Arrays.equals(bytes, bytes(canonical)))
            throw new IllegalArgumentException("quality result shape");
        return value;
    }
    static byte[] digest(byte[] bytes) {
        if (bytes.length > CAP) throw new IllegalArgumentException("quality result size");
        String version = version(JSON.readTree(bytes).path("schemaVersion").asString());
        try { return MessageDigest.getInstance("SHA-256").digest(CanonicalSlotFrame.encodeNonNull("pinpop.extraction-job.selection-result." + version, "QUALITY_V2", new String(bytes, java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String version(String schema) {
        if ("extraction-job-result-envelope.v2".equals(schema)) return "v2";
        if ("extraction-job-result-envelope.v3".equals(schema)) return "v3";
        throw new IllegalArgumentException("quality result version");
    }
    private static byte[] bytes(Object value) {
        var output = new ByteArrayOutputStream() {
            @Override public synchronized void write(int b) { if (count == CAP) throw new TooLarge(); super.write(b); }
            @Override public synchronized void write(byte[] bytes, int offset, int length) { if (length > CAP-count) throw new TooLarge(); super.write(bytes, offset, length); }
        };
        try { JSON.writeValue(output, value); return output.toByteArray(); }
        catch (RuntimeException failure) { for (Throwable t=failure;t!=null;t=t.getCause()) if(t instanceof TooLarge) throw new TooLarge(); throw failure; }
    }
    static final class TooLarge extends RuntimeException { }
}
