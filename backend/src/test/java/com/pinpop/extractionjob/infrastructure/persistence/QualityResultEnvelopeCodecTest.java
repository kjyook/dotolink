package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.CanonicalSlotFrame;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class QualityResultEnvelopeCodecTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String URL = "https://www.instagram.com/p/Daegu123/";
    private static final PlaceSourceInformation INFO = new PlaceSourceInformation(null, List.of("작업하기 좋은 곳"),
            List.of(new PlaceSourceInformation.MentionedItem(PlaceSourceInformation.ItemType.AMENITY, "콘센트")));
    private static ExtractionJobWorkerStore.Completion completion() {
        var missing = new QualityPlaceSelection.Field(null, List.of());
        var recovery = new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND", "SEARCH");
        var place = new QualityPlaceSelection.Entry("pc-1", missing, missing, missing,
                new QualityPlaceSelection.Field("대구 남구 현충로 267", List.of()), missing, null, RegionStatus.MISSING,
                new PlaceCandidateResolutionResponseV4.Lookup(PlaceLookupStatus.NO_CANDIDATE, "KAKAO_ZERO_RESULTS", List.of(),
                    false, 0, 0, 0, "korean-admin-region-v2", new RejectionReasonCounts(0,0,0,0,0,0), false, List.of()),
                "ADDRESS_ONLY", recovery, INFO);
        var selection = new QualityPlaceSelection(new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM", URL, "POST", null, "카페", List.of()), List.of(place), recovery);
        return new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE, false, null, null,
                new ExtractionJobWorkerStore.QualityData(selection, new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null), List.of()));
    }
    @Test void v3PreservesAcceptedDescriptionEvenWithoutCandidatesOrProofAndRedactsLogs() {
        byte[] bytes = QualityResultEnvelopeCodec.encode(completion(), Instant.EPOCH);
        var restored = QualityResultEnvelopeCodec.decode(bytes);
        assertThat(restored.schemaVersion()).isEqualTo("extraction-job-result-envelope.v3");
        assertThat(restored.quality().selection().places().getFirst().sourceInformation()).isEqualTo(INFO);
        assertThat(restored.quality().selection().candidateCount()).isZero();
        assertThat(restored.toString() + restored.quality().selection().places().getFirst() + INFO).doesNotContain("콘센트", "현충로");
    }
    @Test void oldV2BytesKeepOriginalDigestWhilePublicProjectionReceivesNull() throws Exception {
        var root = (ObjectNode) JSON.readTree(QualityResultEnvelopeCodec.encode(completion(), Instant.EPOCH));
        root.put("schemaVersion", "extraction-job-result-envelope.v2");
        ((ObjectNode) root.path("quality").path("selection").path("places").get(0)).remove("sourceInformation");
        byte[] old = JSON.writeValueAsBytes(root), original = old.clone();
        byte[] expected = MessageDigest.getInstance("SHA-256").digest(CanonicalSlotFrame.encodeNonNull(
                "pinpop.extraction-job.selection-result.v2", "QUALITY_V2", new String(old, StandardCharsets.UTF_8)));
        assertThat(QualityResultEnvelopeCodec.decode(old).quality().selection().places().getFirst().sourceInformation()).isNull();
        assertThat(QualityResultEnvelopeCodec.digest(old)).isEqualTo(expected);
        assertThat(old).isEqualTo(original);
        ((ObjectNode) root.path("quality").path("selection").path("places").get(0)).putNull("sourceInformation");
        assertThatThrownBy(() -> QualityResultEnvelopeCodec.decode(JSON.writeValueAsBytes(root))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void newRowsRequireProjectionAndCanonicalEnvelopeRejectsUnknownDuplicateTrailingAndOversize() {
        byte[] valid = QualityResultEnvelopeCodec.encode(completion(), Instant.EPOCH);
        var root = (ObjectNode) JSON.readTree(valid);
        ((ObjectNode) root.path("quality").path("selection").path("places").get(0)).remove("sourceInformation");
        assertThatThrownBy(() -> QualityResultEnvelopeCodec.decode(JSON.writeValueAsBytes(root))).isInstanceOf(IllegalArgumentException.class);
        for (String corrupt : List.of(new String(valid, StandardCharsets.UTF_8) + "{}",
                new String(valid, StandardCharsets.UTF_8).replace("\"profile\":", "\"unknown\":true,\"profile\":"),
                new String(valid, StandardCharsets.UTF_8).replace("\"profile\":", "\"profile\":\"QUALITY_V2\",\"profile\":"))) {
            assertThatThrownBy(() -> QualityResultEnvelopeCodec.decode(corrupt.getBytes(StandardCharsets.UTF_8))).isInstanceOf(RuntimeException.class);
        }
        assertThatThrownBy(() -> QualityResultEnvelopeCodec.decode(new byte[QualityResultEnvelopeCodec.CAP + 1])).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void descriptionUtf8AndUnicodeBoundariesAreExact() {
        assertThat(new PlaceSourceInformation("가".repeat(200), List.of("a".repeat(64)), List.of())).isNotNull();
        assertThatThrownBy(() -> new PlaceSourceInformation("가".repeat(200) + "a", List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlaceSourceInformation(null, List.of("\ud800"), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlaceSourceInformation(null, List.of("\0"), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlaceSourceInformation(null, List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
