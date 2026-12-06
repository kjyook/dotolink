package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class StudyArtifactContractTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static ObjectNode report;
	private static ObjectNode schema;

	@BeforeAll
	static void loadCanonicalArtifacts() throws Exception {
		Path directory = Path.of("..", StudyArtifacts.DIRECTORY);
		report = (ObjectNode) MAPPER.readTree(
				Files.readAllBytes(directory.resolve("study-report-v1.json")));
		schema = (ObjectNode) MAPPER.readTree(
				Files.readAllBytes(directory.resolve("study-report-v1.schema.json")));
	}

	@Test
	void committedCompactReportPassesTheReadOnlyStructuralContract() {
		StudyArtifacts.validateCanonicalReport(report.deepCopy(), schema.deepCopy());

		assertThat(report.path("candidates")).hasSize(445);
		assertThat(report.path("aggregates")).hasSize(8_010);
		assertThat(report.path("selectionVectors")).hasSize(444);
		assertThat(report.path("decision").path("rejectedAlternatives")).hasSize(10);
		assertThat(report.path("decision").path("selectionVector")
				.path("decisionIndex").path("requiredControlId").asText())
				.isEqualTo("current-global-fail-fast");
		assertThat(report.path("decision").path("apifyConcurrency").isNull()).isTrue();
		assertThat(report.path("decision").path("geminiConcurrency").isNull()).isTrue();
		assertThat(report.path("decision").path("kakaoConcurrency").isNull()).isTrue();
		assertThat(report.path("decision").path("pp155Handoff")
				.path("implementationRule").asText())
				.contains("NO_PROVIDER_SEMAPHORES_A_G_K_NORMALIZATION_ONLY")
				.contains("REQUEST_LOCAL_KAKAO_2_MAX_RUNNABLE_2N");
	}

	@Test
	void compactDecisionIndexDeletionAndFairnessPairDriftFailClosed() {
		ObjectNode deleted = report.deepCopy();
		((ObjectNode) deleted.path("decision").path("selectionVector")
				.path("decisionIndex")).remove("finalRunnerUpCandidateId");
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(deleted, schema))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("report schema mismatch");

		ObjectNode wrongPair = report.deepCopy();
		((ObjectNode) wrongPair.path("decision").path("selectionVector")
				.path("decisionIndex"))
				.put("kakaoFairnessLoserCandidateId", "global-n1-q0-fifo");
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(wrongPair, schema))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("fairness loser");
	}

	@Test
	void candidateDeletionAlternativeInjectionAndCatalogDriftFailClosed() {
		ObjectNode deleted = report.deepCopy();
		((tools.jackson.databind.node.ArrayNode) deleted.path("candidates")).remove(444);
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(deleted, schema))
				.isInstanceOf(IllegalStateException.class);

		ObjectNode injected = report.deepCopy();
		((tools.jackson.databind.node.ArrayNode) injected.path("dictionaries")
				.path("candidateIds")).set(1,
						MAPPER.getNodeFactory().textNode("alt-unbounded-queue"));
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(injected, schema))
				.isInstanceOf(IllegalStateException.class);

		ObjectNode reordered = report.deepCopy();
		var alternatives = (tools.jackson.databind.node.ArrayNode) reordered.path("decision")
				.path("rejectedAlternatives");
		var first = alternatives.get(0).deepCopy();
		alternatives.set(0, alternatives.get(1));
		alternatives.set(1, first);
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(reordered, schema))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void metricNullSampleDriftAndFalseNoChangeFailClosed() {
		ObjectNode nullDrift = report.deepCopy();
		var firstAggregate = nullDrift.path("aggregates").get(0);
		((tools.jackson.databind.node.ArrayNode) firstAggregate.path("v")).set(7, nullNode());
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(nullDrift, schema))
				.isInstanceOf(IllegalStateException.class);

		ObjectNode falseNoChange = report.deepCopy();
		((ObjectNode) falseNoChange.path("executorReplay"))
				.put("stopReason", "ELIGIBLE_EXHAUSTED");
		ObjectNode decision = (ObjectNode) falseNoChange.path("decision");
		decision.put("outcome", "NO_CHANGE");
		decision.putNull("selectedCandidateId");
		((ObjectNode) decision.path("pp155Handoff")).put("authority", "RETAIN_BASELINE");
		recomputeDecisionDigest(falseNoChange);
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(falseNoChange, schema))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("untested eligible");
	}

	@Test
	void partialSeedSumAndTopologyBoundDriftFailClosed() {
		ObjectNode partialSeed = report.deepCopy();
		var aggregate = partialSeed.path("aggregates").get(0);
		((tools.jackson.databind.node.ArrayNode) aggregate.path("n")).set(
				7, MAPPER.getNodeFactory().numberNode(29));
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(partialSeed, schema))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("required performance metric missing");

		ObjectNode sumDrift = report.deepCopy();
		var sums = (tools.jackson.databind.node.ArrayNode) sumDrift.path("aggregates")
				.get(0).path("x");
		sums.set(0, MAPPER.getNodeFactory().numberNode(sums.get(0).asLong() + 30));
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(sumDrift, schema))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("sum/count drift");

		ObjectNode boundDrift = report.deepCopy();
		((ObjectNode) boundDrift.path("decision")).put("apifyWaiterBound", 1);
		recomputeDecisionDigest(boundDrift);
		assertThatThrownBy(() -> StudyArtifacts.validateCanonicalReport(boundDrift, schema))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("decision selected topology/cap/bound handoff drift");
	}

	private static tools.jackson.databind.JsonNode nullNode() {
		return tools.jackson.databind.node.NullNode.getInstance();
	}

	private static void recomputeDecisionDigest(ObjectNode changedReport) {
		ObjectNode decision = (ObjectNode) changedReport.path("decision");
		ObjectNode handoff = (ObjectNode) decision.path("pp155Handoff");
		handoff.remove("requiredDecisionDigest");
		String digest = StudyProtocol.sha256(StudyProtocol.canonicalJson(decision));
		handoff.put("requiredDecisionDigest", digest);
		changedReport.put("decisionDigest", digest);
	}
}
