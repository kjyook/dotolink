package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.ModelResponse;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateProfile.Group;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.FlashInput;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.FlashInputOutcome;
import tools.jackson.databind.json.JsonMapper;

class MapFirstArtifactBundleTest {
	static final String OUTPUT = """
			{"facts":[{"field":"FEATURE_REVIEW","value":"조용한 분위기",
			"evidence":[{"sourceId":"kakao-map-basic","quote":"조용한 분위기"}]}],
			"keywordMerges":[{"outputValue":"조용한 분위기","inputFactIds":["map-keyword"]}]}
			""";
	static MapFirstEnrichmentContract.Context context() {
		return MapFirstEnrichmentContract.webContext(MapFirstEnrichmentContractTest.candidate(
				MapFirstEnrichmentContractTest.keyword("map-keyword", "조용한 공간", KakaoMapEvidence.BASIC_SOURCE)),
				KakaoMapEvidenceTest.capture(KakaoMapEvidenceTest.BODY));
	}
	@Test void successorBindsItsOwnPromptAndSchemaWithoutMutatingLegacyBundleOrFactory() {
		var legacy = Search10ArtifactBundle.load();
		var bundle = MapFirstArtifactBundle.load();
		assertThat(bundle.digest()).matches("[a-f0-9]{64}").isEqualTo(MapFirstArtifactBundle.load().digest())
				.isNotEqualTo(legacy.digest());
		assertThat(Search10ArtifactBundle.load().digest()).isEqualTo(legacy.digest());
		assertThat(bundle.manifest()).contains(MapFirstArtifactBundle.VERSION, KakaoMapEvidence.VERSION,
				MapFirstEnrichmentContract.VERSION, MapFirstEnrichmentContract.SEARCH_VERSION);
		assertThat(new NetworkntModelOutputSchemaValidator().isEnforceable(bundle.schema())).isTrue();
		assertThat(bundle.system(MapFirstEnrichmentContract.Stage.MAP)).contains("MAP stage", "REVIEW_SUMMARY");
		assertThat(bundle.system(MapFirstEnrichmentContract.Stage.WEB)).contains("WEB stage", "missingFields", "keywordMerges");
		assertThat(EvaluationCandidateProfile.search10().candidateSchema()).isEqualTo(legacy.candidateSchema());
	}
	@Test void exactSerializedRequestIncludesCoverageAndLockedFactsWhileRetainingFullInput() {
		var profile = EvaluationCandidateProfile.mapFirst(context());
		var capture = KakaoMapEvidenceTest.capture("#### 메뉴\n" + "설명 ".repeat(6000) + "끝메뉴 9,000원");
		var input = profile.prepare(MapFirstEnrichmentContractTest.target(), capture.sources(), Group.PRIMARY);
		assertThat(input.withinCaps()).isTrue();
		assertThat(input.requestBytes()).isEqualTo(bytes(input.wireRequestBody()));
		var json = JsonMapper.builder().build();
		var request = json.readTree(input.wireRequestBody());
		assertThat(request.get("store").booleanValue()).isFalse();
		String untrusted = request.get("contents").get(0).get("parts").get(0).get("text").stringValue();
		assertThat(untrusted).isEqualTo(input.inputText());
		var document = json.readTree(untrusted.substring("UNTRUSTED_SOURCE_DATA_JSON\n".length()));
		assertThat(document.get("untrustedSources").get(0).get("text").stringValue().length())
				.isEqualTo(capture.sources().getFirst().text().length());
		assertThat(document.get("mapFirst").get("mapFacts").get(0).get("factId").stringValue())
				.isEqualTo("map-keyword");
		assertThat(input.toString()).doesNotContain("끝메뉴", "조용한 공간");
		assertThat(request.get("generationConfig").get("responseJsonSchema").get("properties")
				.get("keywordMerges")).isNotNull();
	}
	@Test void extendedOutputIsOptInAndLegacyAdapterKeepsRejectingUnknownFields() {
		var capture = KakaoMapEvidenceTest.capture(KakaoMapEvidenceTest.BODY);
		var input = new FlashInput(FlashInputOutcome.READY, capture.sources());
		var successor = EvaluationCandidateAdapter.mapFirst(context()).runSearch10(Arm.C,
				MapFirstEnrichmentContractTest.target(), input, ignored -> new ModelResponse(FinishReason.STOP, OUTPUT));
		assertThat(successor.candidate().outcome()).isEqualTo(CandidateOutcome.SUCCESS);
		assertThat(successor.keywordMerges()).singleElement().satisfies(merge ->
				assertThat(merge.inputFactIds()).containsExactly("map-keyword"));
		assertThat(EvaluationCandidateAdapter.search10().runSearch10(Arm.C,
				MapFirstEnrichmentContractTest.target(), input, ignored -> new ModelResponse(FinishReason.STOP, OUTPUT))
				.candidate().outcome()).isEqualTo(CandidateOutcome.SCHEMA_REJECTED);
	}
	@Test void outputRecoveryRemainsBoundedAndInputLimitStillStopsImmediately() {
		var capture = KakaoMapEvidenceTest.capture(KakaoMapEvidenceTest.BODY);
		var input = new FlashInput(FlashInputOutcome.READY, capture.sources());
		AtomicInteger calls = new AtomicInteger();
		var output = EvaluationCandidateAdapter.mapFirst(context()).runSearch10(Arm.C,
				MapFirstEnrichmentContractTest.target(), input, invocation -> {
					int call = calls.incrementAndGet();
					if (call == 1) return new ModelResponse(FinishReason.MAX_TOKENS, "{");
					return new ModelResponse(FinishReason.STOP,
							invocation.group() == Group.FEATURES_REVIEWS ? OUTPUT : "{\"facts\":[]}");
				});
		assertThat(calls).hasValue(4);
		assertThat(output.keywordMerges()).hasSize(1);
		calls.set(0);
		var stopped = EvaluationCandidateAdapter.mapFirst(context()).runSearch10(Arm.C,
				MapFirstEnrichmentContractTest.target(), input, invocation -> {
					if (calls.incrementAndGet() == 1) return new ModelResponse(FinishReason.MAX_TOKENS, "{");
					throw new EvaluationCandidateAdapter.TransportFailure(CandidateOutcome.INPUT_LIMIT);
				});
		assertThat(stopped.candidate().outcome()).isEqualTo(CandidateOutcome.INPUT_LIMIT);
		assertThat(calls).hasValue(2);
	}
}
