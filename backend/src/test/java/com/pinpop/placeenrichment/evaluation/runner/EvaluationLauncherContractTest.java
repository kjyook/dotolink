package com.pinpop.placeenrichment.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EvaluationLauncherContractTest {

	private static final String LAUNCHER =
			"scripts/run-place-enrichment-search-llm-evaluation.sh";

	@Test
	void malformedInvocationRefusesBeforeGradleOrProviderCode() throws Exception {
		Process process = new ProcessBuilder("/bin/bash", LAUNCHER)
				.directory(repository().toFile()).start();

		assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
		assertThat(process.exitValue()).isEqualTo(64);
		assertThat(process.getInputStream().readAllBytes()).isEmpty();
		assertThat(new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8))
				.isEqualTo("evaluation launcher refused before provider calls\n");
	}

	@ParameterizedTest
	@ValueSource(strings = {"place-enrichment-search-llm-evaluation", "place-enrichment-chat-review-evaluation", "place-enrichment-pilot-minimal-repair", "place-enrichment-gemini-candidate-wire-compatibility"})
	void historicalExecutionNamespaceCannotStartOrCleanUpTheSuccessorTask(String feature) throws Exception {
		String record = "docs/executions/" + feature + "/pilot-1.md";
		for (String[] command : new String[][] {
				{"/bin/bash", LAUNCHER, record},
				{"/bin/bash", LAUNCHER, "--cleanup-review-bundle", record, "/unused/review", "/unused/receipt"}}) {
			Process process = new ProcessBuilder(command).directory(repository().toFile()).start();
			assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
			assertThat(process.exitValue()).isEqualTo(64);
			assertThat(process.getInputStream().readAllBytes()).isEmpty();
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"place-enrichment-search-selection-relaxation/pilot-002",
			"place-enrichment-conflict-priority-parking-repair/pilot-007",
			"place-enrichment-conflict-priority-evaluation/pilot-007",
			"place-enrichment-conflict-menu-evaluation/pilot-006"})
	void oldApprovedPilotCannotStartTheNewPaidRun(String oldRecord) throws Exception {
		String record = "docs/executions/" + oldRecord + ".md";
		Process process = new ProcessBuilder("/bin/bash", LAUNCHER, record)
				.directory(repository().toFile()).start();
		assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
		assertThat(process.exitValue()).isEqualTo(64);
		assertThat(new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8))
				.isEqualTo("evaluation launcher refused before provider calls\n");
	}

	@Test
	void mergedApprovalAndFreshCleanBuildPrecedeTheOnlyOptInTask() throws Exception {
		String source = Files.readString(repository().resolve(LAUNCHER));
		String build = Files.readString(repository().resolve("backend/build.gradle"));
		String cleanup = Files.readString(repository().resolve(
				"backend/src/test/java/com/pinpop/placeenrichment/evaluation/runner/"
				+ "EvaluationEvidenceCleanupMain.java"));

		assertThat(source.indexOf("validate-executions.sh --require-merged-approved"))
				.isPositive().isLessThan(source.indexOf("./backend/gradlew"));
		assertThat(source).contains("--offline", "--no-daemon",
				"docs/executions/(place-enrichment-evaluation-authority-format"
						+ "|place-enrichment-search-source-fallback|place-enrichment-kakao-map-first-keywords|place-enrichment-map-first-price-keyword-repair)/",
				"|place-enrichment-conflict-priority-evaluation|place-enrichment-conflict-menu-evaluation)/",
				"clean placeEnrichmentSearchLlmEvaluation", "PINPOP_EVALUATION_TAVILY_BASE_URI",
				"PINPOP_EVALUATION_GEMINI_BASE_URI", "--cleanup-review-bundle",
				"PINPOP_EVALUATION_PREDECESSOR_RECORD",
				"PINPOP_EVALUATION_RESEARCH_PRODUCER_RECORD",
				"PINPOP_EVALUATION_REVIEW_COMPLETE",
				"placeEnrichmentSearchLlmEvaluationCleanup")
				.doesNotContain("curl", "wget", "api.tavily.com",
						"generativelanguage.googleapis.com");
		// The provider-free server-response/client compatibility runner also runs from the repository root.
		assertThat(build).contains("tasks.register('serverPhotoClientCompatibility', Exec)");
		// Exclude only the approved provider-free Git identity probe, preserving the original launcher boundary.
		String resourceIdentityProbe = "def output = providers.exec { workingDir rootProject.projectDir.parentFile; commandLine(['/usr/bin/git'] + args) }";
		assertThat(build).contains(resourceIdentityProbe, "tasks.register('sharedEnrichmentStabilitySourceCheck')");
		assertThat(build.replace(resourceIdentityProbe, "").split("workingDir rootProject.projectDir.parentFile", -1)).hasSize(4);
		assertThat(cleanup).contains(
				"new EvaluationExecutionGate.GitRepositoryInspector().verifyCleanup(repository, record)");
	}

	private static Path repository() {
		Path current = Path.of("").toAbsolutePath().normalize();
		return Files.isDirectory(current.resolve("backend")) ? current : current.getParent();
	}
}
