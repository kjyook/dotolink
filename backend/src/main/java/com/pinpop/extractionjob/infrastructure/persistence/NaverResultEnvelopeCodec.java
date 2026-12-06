package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.CanonicalSlotFrame;
import com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase;
import com.pinpop.placeresolution.application.port.in.TikTokDurableSelection;
import com.pinpop.placeresolution.application.port.in.YoutubeDurableSelection;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Quote-free successor with an independent schema, digest frame and encryption AAD. */
final class NaverResultEnvelopeCodec {
    static final int CAP=262144;
    private static final String V1 = "extraction-job-result-envelope.naver.v1";
    private static final String V2 = "extraction-job-result-envelope.naver.v2";
    private static final String V3 = "extraction-job-result-envelope.naver.v3";
    private static final String V4 = "extraction-job-result-envelope.naver.v4";
    private static final String V5 = "extraction-job-result-envelope.naver.v5";
    private static final String YOUTUBE = "extraction-job-result-envelope.naver.youtube.v1";
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    record Envelope(String schemaVersion,String profile,ExtractionJobWorkerStore.NaverData naver,String sourceContentSha256,String extractionContractSha256,String extractionOutputSha256,Instant providerObservedAt) {
        @Override public String toString(){return "NaverResultEnvelope[redacted]";}
    }
    static byte[] encode(ExtractionJobWorkerStore.Completion completion,Instant observed) {
        return encode(completion, observed, "INSTAGRAM");
    }

    static byte[] encode(ExtractionJobWorkerStore.Completion completion, Instant observed, String sourcePlatform) {
        var ref=completion.snapshotIdentity();
        var payloadSchema = payloadVersion(completion.naver(), sourcePlatform);
        if (V1.equals(payloadSchema))
            throw new IllegalArgumentException("result version does not belong to the Instagram producer");
        var value=new Envelope(payloadSchema,"NAVER_V1",completion.naver(),
                ref==null?null:HexFormat.of().formatHex(ref.sourceContentSha256()),ref==null?null:HexFormat.of().formatHex(ref.extractionContractSha256()),ref==null?null:HexFormat.of().formatHex(ref.extractionOutputSha256()),observed);
        requirePayloadVersion(value, sourcePlatform);
        return bytes(value);
    }
    static Envelope decode(byte[] bytes) {
        return decode(bytes, "INSTAGRAM");
    }

    static Envelope decode(byte[] bytes, String sourcePlatform) {
        if(bytes==null||bytes.length>CAP)throw new IllegalArgumentException("Naver result size");
        var value=JSON.readValue(bytes,Envelope.class);
        if(!"NAVER_V1".equals(value.profile())||value.naver()==null||!Arrays.equals(bytes,bytes(value)))throw new IllegalArgumentException("Naver result shape");
        requirePayloadVersion(value, sourcePlatform);
        return value;
    }
    private static void requirePayloadVersion(Envelope value, String sourcePlatform) {
        if (!payloadVersion(value.naver(), sourcePlatform).equals(value.schemaVersion()))
            throw new IllegalArgumentException("Naver result payload version");
        if (!"INSTAGRAM".equals(sourcePlatform)
                && (value.sourceContentSha256() != null || value.extractionContractSha256() != null
                        || value.extractionOutputSha256() != null))
            throw new IllegalArgumentException("Social video results cannot reference an Instagram source snapshot");
    }
    private static String payloadVersion(ExtractionJobWorkerStore.NaverData data, String sourcePlatform) {
        var root = JSON.readTree(data.payload());
        if (!root.isObject()) throw new IllegalArgumentException("Naver result payload shape");
        boolean tiktok = "TIKTOK".equals(root.path("source").path("platform").asString());
        boolean youtube = "YOUTUBE".equals(root.path("source").path("platform").asString());
        if ("YOUTUBE".equals(sourcePlatform)) {
            if (!youtube || !YoutubeDurableSelection.SCHEMA_VERSION.equals(root.path("schemaVersion").asString())
                    || root.has("ocrEntryIds")) throw new IllegalArgumentException("YouTube durable source required");
            return YOUTUBE;
        }
        if ("TIKTOK".equals(sourcePlatform)) {
            if (!tiktok) throw new IllegalArgumentException("TikTok durable source required");
            return switch (root.path("schemaVersion").asString()) {
                case TikTokDurableSelection.SCHEMA_VERSION -> {
                    if (root.has("ocrEntryIds")) throw new IllegalArgumentException("unexpected TikTok OCR entry IDs");
                    yield V4;
                }
                case TikTokDurableSelection.OCR_SCHEMA_VERSION -> {
                    var ids = root.path("ocrEntryIds");
                    if (!"PHOTO".equals(root.path("source").path("contentType").asString())
                            || !validOcrDiscriminator(ids, root.path("places")))
                        throw new IllegalArgumentException("invalid TikTok OCR discriminator");
                    yield V5;
                }
                default -> throw new IllegalArgumentException("TikTok durable source required");
            };
        }
        if (!"INSTAGRAM".equals(sourcePlatform) || tiktok || youtube)
            throw new IllegalArgumentException("Naver result source platform");
        var version = root.path("schemaVersion");
        if (version.isMissingNode()) return V1;
        return switch (version.asString()) {
            case "naver-source-durable.v2" -> V2;
            case "naver-source-durable.v3" -> V3;
            case NaverDurableSourceUseCase.CONFIRMATION_SCHEMA -> V4;
            default -> throw new IllegalArgumentException("Naver result payload version");
        };
    }
    private static boolean validOcrDiscriminator(tools.jackson.databind.JsonNode ids, tools.jackson.databind.JsonNode places) {
        if (!ids.isArray() || ids.isEmpty() || ids.size() > 10 || !places.isArray() || places.size() > 10) return false;
        var selected = new java.util.LinkedHashSet<String>();
        for (var id : ids) {
            if (!id.isString() || !selected.add(id.stringValue())) return false;
        }
        var ordered = new java.util.ArrayList<String>();
        for (var row : places) {
            var id = row.path("placeContextId");
            var candidates = row.path("lookup").path("candidates");
            if (id.isString() && selected.contains(id.stringValue()) && candidates.isArray() && !candidates.isEmpty())
                ordered.add(id.stringValue());
        }
        return ordered.equals(java.util.List.copyOf(selected));
    }

    static byte[] digest(byte[] bytes) {
        var version = switch (JSON.readTree(bytes).path("schemaVersion").asString()) {
            case V1 -> "pinpop.extraction-job.selection-result.naver.v1";
            case V2 -> "pinpop.extraction-job.selection-result.naver.v2";
            case V3 -> "pinpop.extraction-job.selection-result.naver.v3";
            case V4 -> "pinpop.extraction-job.selection-result.naver.v4";
            case V5 -> "pinpop.extraction-job.selection-result.naver.v5";
            case YOUTUBE -> "pinpop.extraction-job.selection-result.naver.youtube.v1";
            default -> throw new IllegalArgumentException("Naver result envelope version");
        };
        try{return MessageDigest.getInstance("SHA-256").digest(CanonicalSlotFrame.encodeNonNull(version,"NAVER_V1",new String(bytes,StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static byte[] bytes(Object value) {
        var stream=new java.io.ByteArrayOutputStream(){
            @Override public synchronized void write(int b){if(count==CAP)throw new TooLarge();super.write(b);}
            @Override public synchronized void write(byte[] b,int off,int len){if(len>CAP-count)throw new TooLarge();super.write(b,off,len);}
        };
        try{JSON.writeValue(stream,value);return stream.toByteArray();}
        catch(RuntimeException error){for(Throwable t=error;t!=null;t=t.getCause())if(t instanceof TooLarge)throw new TooLarge();throw error;}
    }
    static final class TooLarge extends RuntimeException { }
}
