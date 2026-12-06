package com.pinpop.extractionjob.infrastructure.persistence;
import static org.assertj.core.api.Assertions.*;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
class NaverResultEnvelopeCodecTest {
    @Test void confirmationEnvelopeAndLegacyReadersKeepDistinctBoundDigests(){
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        var digests=new HashSet<String>();
        for(int version:List.of(2,3,4)){
            var data=new ExtractionJobWorkerStore.NaverData(UUID.randomUUID(),
                    ("{\"schemaVersion\":\"naver-source-durable.v"+version+"\"}").getBytes(StandardCharsets.UTF_8),0,false,List.of(new ExtractionJobWorkerStore.Right("NAVER_LOCAL","test","a".repeat(64),List.of("name"),Instant.parse("2026-10-17T00:00:00Z"),Instant.parse("2026-10-18T00:00:00Z"))));
            var envelope=new NaverResultEnvelopeCodec.Envelope("extraction-job-result-envelope.naver.v"+version,"NAVER_V1",data,null,null,null,Instant.parse("2026-10-16T00:00:00Z"));
            byte[] bytes=json.writeValueAsBytes(envelope);
            assertThat(NaverResultEnvelopeCodec.decode(bytes).naver().payload()).isEqualTo(data.payload());
            digests.add(HexFormat.of().formatHex(NaverResultEnvelopeCodec.digest(bytes)));
            var wrong=new NaverResultEnvelopeCodec.Envelope("extraction-job-result-envelope.naver.v1","NAVER_V1",data,null,null,null,envelope.providerObservedAt());
            assertThatThrownBy(()->NaverResultEnvelopeCodec.decode(json.writeValueAsBytes(wrong))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(digests).hasSize(3);
    }
    @Test void currentOuterVersionRequiresTheCurrentInnerVersionAndUsesADistinctDigestNamespace(){
        var rights=List.of(new ExtractionJobWorkerStore.Right("NAVER_LOCAL","test","a".repeat(64),List.of("name"),Instant.parse("2026-10-17T00:00:00Z"),Instant.parse("2026-10-18T00:00:00Z")));
        var data=new ExtractionJobWorkerStore.NaverData(UUID.randomUUID(),"{\"schemaVersion\":\"naver-source-durable.v2\"}".getBytes(StandardCharsets.UTF_8),0,false,rights);
        var value=new NaverResultEnvelopeCodec.Envelope("extraction-job-result-envelope.naver.v2","NAVER_V1",data,null,null,null,Instant.parse("2026-10-16T00:00:00Z"));
        var json=tools.jackson.databind.json.JsonMapper.builder().build();byte[] current=json.writeValueAsBytes(value);assertThat(NaverResultEnvelopeCodec.decode(current).naver().payload()).isEqualTo(data.payload());
        byte[] mislabeled=new String(current,StandardCharsets.UTF_8).replace("extraction-job-result-envelope.naver.v2","extraction-job-result-envelope.naver.v1").getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(()->NaverResultEnvelopeCodec.decode(mislabeled)).isInstanceOf(IllegalArgumentException.class);assertThat(NaverResultEnvelopeCodec.digest(current)).isNotEqualTo(NaverResultEnvelopeCodec.digest(mislabeled));
        var oldData=new ExtractionJobWorkerStore.NaverData(data.dataEpoch(),"{}".getBytes(StandardCharsets.UTF_8),0,false,rights);
        var old=new NaverResultEnvelopeCodec.Envelope("extraction-job-result-envelope.naver.v1","NAVER_V1",oldData,null,null,null,value.providerObservedAt());
        assertThat(NaverResultEnvelopeCodec.decode(json.writeValueAsBytes(old)).schemaVersion()).endsWith("naver.v1");
        var corrupt=new NaverResultEnvelopeCodec.Envelope(value.schemaVersion(),value.profile(),oldData,null,null,null,value.providerObservedAt());assertThatThrownBy(()->NaverResultEnvelopeCodec.decode(json.writeValueAsBytes(corrupt))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void rejectsCrossChannelEnvelopeAndCacheReferences() {
        var rights = List.of(new ExtractionJobWorkerStore.Right("NAVER_LOCAL", "test", "a".repeat(64),
                List.of("name"), Instant.parse("2026-10-17T00:00:00Z"), Instant.parse("2026-10-18T00:00:00Z")));
        byte[] payload = "{\"schemaVersion\":\"naver-source-durable.v4\",\"source\":{\"platform\":\"TIKTOK\"}}"
                .getBytes(StandardCharsets.UTF_8);
        var data = new ExtractionJobWorkerStore.NaverData(UUID.randomUUID(), payload, 0, false, rights);
        String version = "extraction-job-result-envelope.naver.v4";
        Instant observed = Instant.parse("2026-10-16T00:00:00Z");
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        byte[] envelope = json.writeValueAsBytes(new NaverResultEnvelopeCodec.Envelope(
                version, "NAVER_V1", data, null, null, null, observed));
        assertThat(NaverResultEnvelopeCodec.decode(envelope, "TIKTOK").naver().payload()).isEqualTo(payload);
        assertThatThrownBy(() -> NaverResultEnvelopeCodec.decode(envelope)).isInstanceOf(IllegalArgumentException.class);
        byte[] instagramPayload = "{\"schemaVersion\":\"naver-source-durable.v4\",\"source\":{},\"confirmations\":[]}"
                .getBytes(StandardCharsets.UTF_8);
        var instagramData = new ExtractionJobWorkerStore.NaverData(data.dataEpoch(), instagramPayload, 0, false, rights);
        byte[] instagramEnvelope = json.writeValueAsBytes(new NaverResultEnvelopeCodec.Envelope(
                version, "NAVER_V1", instagramData, "a".repeat(64), "b".repeat(64), "c".repeat(64), observed));
        assertThat(NaverResultEnvelopeCodec.decode(instagramEnvelope).naver().payload()).isEqualTo(instagramPayload);
        assertThatThrownBy(() -> NaverResultEnvelopeCodec.decode(instagramEnvelope, "TIKTOK"))
                .isInstanceOf(IllegalArgumentException.class);
        byte[] withSnapshot = json.writeValueAsBytes(new NaverResultEnvelopeCodec.Envelope(
                version, "NAVER_V1", data, "a".repeat(64), null, null, observed));
        assertThatThrownBy(() -> NaverResultEnvelopeCodec.decode(withSnapshot, "TIKTOK"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
