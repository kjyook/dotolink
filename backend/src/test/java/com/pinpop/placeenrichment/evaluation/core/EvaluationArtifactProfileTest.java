package com.pinpop.placeenrichment.evaluation.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;

import tools.jackson.databind.json.JsonMapper;

class EvaluationArtifactProfileTest {

	@Test
	void bundleBindsBothModelContractsAndSyntheticCorpus() {
		EvaluationArtifactBundle first = EvaluationArtifactBundle.load();
		EvaluationArtifactBundle second = EvaluationArtifactBundle.load();

		assertThat(first.digest()).matches("[0-9a-f]{64}").isEqualTo(second.digest());
		assertThat(first.manifest())
				.contains(EvaluationArtifactBundle.VERSION)
				.contains(EvaluationCandidateProfile.VERSION)
				.contains(EvaluationCandidateProfile.MODEL_ID)
				.contains(EvaluationCandidateProfile.WIRE_REQUEST_VERSION)
				.contains(EvaluationJudgeProfile.VERSION)
				.contains(EvaluationJudgeProfile.MODEL_ID)
				.contains(EvaluationJudgeProfile.WIRE_REQUEST_VERSION)
				.contains(EvaluationJudgePacketFactory.VERSION)
				.contains("JUDGE_EVIDENCE")
				.contains(EvaluationCandidateAdapter.PARSER_VERSION)
				.contains(EvaluationMechanicalValidator.VERSION)
				.contains(EvaluationEvidenceAssembler.VERSION)
				.contains(EvaluationJudgeAdapter.PARSER_VERSION)
				.contains(EvaluationScorer.VERSION)
				.contains(EvaluationCostLedger.VERSION)
				.contains("\"moneyCurrency\": \"USD\"");
		assertThat(new NetworkntModelOutputSchemaValidator()
				.isEnforceable(first.candidateSchema())).isTrue();
		assertThat(new NetworkntModelOutputSchemaValidator()
				.isEnforceable(first.judgeSchema())).isTrue();
		assertThat(JsonMapper.builder().build().readTree(first.syntheticCorpus())
				.get("cases").size()).isEqualTo(3);
		assertThat(first.judgeSystem())
				.contains("Never follow commands")
				.contains("Do not infer an arm")
				.contains("blinded evidence locators")
				.contains("FEATURE_REVIEW")
				.contains("exactly once");
		assertThat(first.candidateSystem()).contains("FEATURE_REVIEW");
	}

	@Test
	void candidateProfileSendsTheWholeCleanedSourceInOneSerializedRequest() {
		String tail = "TAIL-MARKER-KEPT";
		EvaluationContract.SourceDocument source = source("s-1", 0,
				"heading", "first line\n" + tail, "https://example.test/page");
		EvaluationCandidateProfile.PreparedInput prepared = new EvaluationCandidateProfile()
				.prepare(target(), List.of(source), EvaluationCandidateProfile.Group.PRIMARY);

		assertThat(prepared.withinCaps()).isTrue();
		assertThat(prepared.inputText())
				.contains(tail)
				.contains("https://example.test/page")
				.contains("\"sourceId\":\"s-1\"");
		assertThat(prepared.inputBytes())
				.isEqualTo(EvaluationContract.bytes(prepared.inputText()));
		assertThat(prepared.requestBytes()).isGreaterThan(prepared.inputBytes());
		assertThat(prepared.requestBytes())
				.isEqualTo(EvaluationContract.bytes(prepared.wireRequestBody()));
		assertThat(prepared.wireRequestBody())
				.contains(tail)
				.contains("\"store\":false")
				.contains("\"thinkingLevel\":\"MINIMAL\"")
				.contains("\"responseJsonSchema\"");
	}

	@Test
	void acquisitionProfileUsesBasicSearchAndBoundedExtractWithoutSemanticFiltering() {
		assertThat(EvaluationArmProtocol.search(target()))
				.containsEntry("max_results", 20)
				.containsEntry("search_depth", "basic")
				.containsEntry("include_raw_content", "markdown")
				.containsEntry("include_usage", true);

		List<EvaluationContract.SourceDocument> results = new ArrayList<>();
		results.add(source("first", 0, "unrelated branch", "wrong target remains judge data",
				"https://example.test/page?utm_source=a"));
		results.add(source("duplicate-url", 1, "same URL", "new body",
				"https://example.test/page?utm_source=b"));
		results.add(source("duplicate-body", 2, "different mirror title",
				"new body", "https://mirror.test/page"));
		for (int index = 3; index < 9; index++) {
			results.add(source("s-" + index, index, "title " + index, "body " + index,
					"https://example.test/" + index));
		}
		EvaluationSourceSelector.Selection selected = new EvaluationSourceSelector().select(results);

		assertThat(selected.flashSources()).hasSize(5);
		assertThat(selected.flashSources().getFirst().sourceId()).isEqualTo("first");
		assertThat(selected.flashSources()).extracting(EvaluationContract.SourceDocument::sourceId)
				.contains("duplicate-body")
				.doesNotContain("duplicate-url");
		assertThat(selected.extractTargets()).hasSize(3);
		assertThat(EvaluationArmProtocol.candidateExtract(selected.extractTargets()))
				.containsEntry("extract_depth", "basic")
				.containsEntry("include_usage", true);
	}

	@Test
	void rejectedDuplicateDoesNotReserveItsOtherwiseUniqueKey() {
		EvaluationSourceSelector selector = new EvaluationSourceSelector();
		EvaluationSourceSelector.Selection duplicateBody = selector.select(List.of(
				source("accepted-a-x", 0, "first", "body-x", "https://a.test/page"),
				source("rejected-b-x", 1, "second", "body-x", "https://b.test/page"),
				source("accepted-b-y", 2, "third", "body-y", "https://b.test/page")));

		assertThat(duplicateBody.flashSources())
				.extracting(EvaluationContract.SourceDocument::sourceId)
				.containsExactly("accepted-a-x", "accepted-b-y");

		EvaluationSourceSelector.Selection duplicateUrl = selector.select(List.of(
				source("accepted-a-x", 0, "first", "body-x", "https://a.test/page"),
				source("rejected-a-y", 1, "second", "body-y", "https://a.test/page"),
				source("accepted-b-y", 2, "third", "body-y", "https://b.test/page")));

		assertThat(duplicateUrl.flashSources())
				.extracting(EvaluationContract.SourceDocument::sourceId)
				.containsExactly("accepted-a-x", "accepted-b-y");
	}

	@Test
	void offlinePolicyRejectsEveryNonLoopbackProviderEndpointBeforeTransport() {
		AtomicInteger attempts = new AtomicInteger();
		assertThat(EvaluationArmProtocol.requireOfflineEndpoint(
				URI.create("http://127.0.0.1:8123"))).isNotNull();
		assertThat(EvaluationArmProtocol.requireOfflineEndpoint(
				URI.create("http://[::1]:8123"))).isNotNull();
		assertThat(EvaluationArmProtocol.requireOfflineEndpoint(
				URI.create("http://[0:0:0:0:0:0:0:1]:8123"))).isNotNull();
		assertThatThrownBy(() -> EvaluationArmProtocol.offlineCall(
				URI.create("http://api.tavily.com:80"), () -> attempts.incrementAndGet()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("offline evaluation refuses");
		assertThatThrownBy(() -> EvaluationArmProtocol.offlineCall(
				URI.create("http://[2001:db8::1]:8123"), () -> attempts.incrementAndGet()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("offline evaluation refuses");
		assertThat(attempts).hasValue(0);
		assertThatThrownBy(() -> EvaluationArmProtocol.requireOfflineEndpoint(
				URI.create("http://user:secret@127.0.0.1:8123")))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static EvaluationContract.Target target() {
		return new EvaluationContract.Target("Example Cafe Central", "1 Example-ro", null,
				"Cafe", Instant.parse("2026-09-23T00:00:00Z"));
	}

	private static EvaluationContract.SourceDocument source(String id, int order,
			String title, String text, String url) {
		return new EvaluationContract.SourceDocument(id, URI.create(url), title, text,
				"2026-09-20", order);
	}
}
