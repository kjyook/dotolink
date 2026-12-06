package com.pinpop.placeenrichment.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.pinpop.placeenrichment.evaluation.core.Search10ArtifactBundle;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class EvaluationExecutionGateTest {

	private static final ObjectMapper JSON = JsonMapper.builder().build();

	@TempDir Path temporary;

	@Test void repairAuthoritySeparatesMap60SecondsFromWebTimeouts() throws Exception {
		var approved = gate().approve(repairFixture(authority -> { }).inputs());
		assertThat(approved.record().relativePath()).contains(EvaluationRunProtocol.MAP_REPAIR_FEATURE_SLUG);
		var authority = approved.record().authority();
		assertThat(authority.repair()).isTrue();
		assertThat(authority.requiredCallCap()).isEqualTo(15);
		assertThat(authority.requiredMaximumUsd()).isEqualByComparingTo("15");
		assertThat(authority.operations().get(EvaluationRunProtocol.Operation.MAP_EXTRACT).timeout()).isEqualTo(java.time.Duration.ofSeconds(60));
		assertThat(authority.operations().get(EvaluationRunProtocol.Operation.ADVANCED_EXTRACT).timeout()).isEqualTo(java.time.Duration.ofSeconds(10));
	}

	@ParameterizedTest @ValueSource(strings = {"BASIC_EXTRACT", "ADVANCED_EXTRACT", "SEARCH", "FLASH"})
	@SuppressWarnings("unchecked")
	void repairAuthorityCannotExtendInheritedWebOrModelTimeouts(String operation) throws Exception {
		var fixture = repairFixture(authority -> {
			var operations = (Map<String, Object>) authority.get("operations");
			((Map<String, Object>) operations.get(operation)).put("timeoutMillis", 60_000);
		});
		assertThatThrownBy(() -> gate().approve(fixture.inputs())).isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("operation timeout must match the approved stage policy");
	}

	@ParameterizedTest @ValueSource(strings = {"missingMap", "wrongMapTimeout", "oldAuthority"})
	@SuppressWarnings("unchecked")
	void repairNamespaceCannotBorrowOldOperationsOrApproval(String invalid) throws Exception {
		Fixture fixture = repairFixture(authority -> {
			var operations = (Map<String, Object>) authority.get("operations");
			if (invalid.equals("missingMap")) operations.remove("MAP_EXTRACT");
			if (invalid.equals("wrongMapTimeout")) ((Map<String, Object>) operations.get("MAP_EXTRACT")).put("timeoutMillis", 10_000);
		});
		if (invalid.equals("oldAuthority")) {
			Path record = fixture.inputs().executionRecord();
			Files.writeString(record, Files.readString(record).replace(EvaluationRunProtocol.MAP_REPAIR_AUTHORITY_VERSION,
					EvaluationRunProtocol.MAP_FIRST_AUTHORITY_VERSION));
		}
		assertThatThrownBy(() -> gate().approve(fixture.inputs())).isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class);
	}

	@Test
	void mapFirstAuthorityBindsNewArtifactsAndReservesBothModelRecoveries() throws Exception {
		Fixture fixture = mapFirstFixture(authority -> { });
		var approved = gate().approve(fixture.inputs());
		assertThat(approved.record().relativePath()).contains(EvaluationRunProtocol.MAP_FIRST_FEATURE_SLUG);
		assertThat(approved.record().authority().mapFirst()).isTrue();
		assertThat(approved.record().authority().requiredMaximumUsd()).isEqualByComparingTo("15");
		assertThat(approved.record().authority().requiredCallCap()).isEqualTo(15);
		assertThat(approved.artifactDigest()).isEqualTo(
				com.pinpop.placeenrichment.evaluation.core.MapFirstArtifactBundle.load().digest());
	}

	@ParameterizedTest
	@ValueSource(strings = {"attemptBudgetUsd", "availableCreditsUsd", "callCap", "artifactDigest"})
	void mapFirstRejectsOldLimitsAndOldArtifactsBeforeAnyProvider(String field) throws Exception {
		Fixture fixture = mapFirstFixture(authority -> authority.put(field,
				field.equals("artifactDigest") ? Search10ArtifactBundle.load().digest() : 10));
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class);
	}

	@Test
	void mapFirstNamespaceCannotBeApprovedUsingAnOldAuthorityVersion() throws Exception {
		Fixture fixture = mapFirstFixture(authority -> { });
		Path path = fixture.inputs().executionRecord();
		Files.writeString(path, Files.readString(path).replace(EvaluationRunProtocol.MAP_FIRST_AUTHORITY_VERSION,
				EvaluationRunProtocol.SUCCESSOR_AUTHORITY_VERSION));
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("evaluation authority version is invalid");
	}

	@Test
	void exactApprovedRecordCorpusArtifactsBudgetAndCredentialsPass() throws Exception {
		Fixture fixture = fixture(authority -> { });
		EvaluationExecutionGate gate = gate();

		EvaluationExecutionGate.ApprovedRun approved = gate.approve(fixture.inputs());

		assertThat(approved.record().executionId()).isEqualTo("pilot-1");
		assertThat(approved.corpus().cases()).hasSize(1);
		assertThat(approved.tavilyCredential()).isEqualTo("tavily-secret");
		assertThat(approved.geminiCredential()).isEqualTo("gemini-secret");
		assertThat(approved.sourceDigest()).isEqualTo(RunnerTestFixtures.DIGEST);
	}

	@Test
	void newAuthorityRequiresOneCanonicalHeadingAndCompleteJsonFence() throws Exception {
		Fixture fixture = fixture(authority -> { });
		Path recordPath = fixture.inputs().executionRecord();
		String original = Files.readString(recordPath);
		Files.writeString(recordPath, original.replace("## Evaluation Authority\n\n```json",
				"## Evaluation Authority\n```json"));
		assertThat(gate().approve(fixture.inputs()).record().executionId()).isEqualTo("pilot-1");
		Files.writeString(recordPath, original.replace("\n## Evaluation Authority\n",
				"\n```md\n## Evaluation Authority\n```\n\n## Evaluation Authority\n"));
		assertThat(gate().approve(fixture.inputs()).record().executionId()).isEqualTo("pilot-1");

		Files.writeString(recordPath, original.replace("\n## Evaluation Authority\n",
				"\n    ## Evaluation Authority\n"));
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("evaluation authority section is missing");

		Files.writeString(recordPath, original.replace("\n## Evaluation Authority\n",
				"\n## Evaluation Authority\n\n## Evaluation Authority\n"));
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("evaluation authority section is duplicated");

		Files.writeString(recordPath, original.replace("\n```\n", "\n"));
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("evaluation authority JSON fence is incomplete");

		Files.writeString(recordPath, original.replace("## Result Summary", "## Other Summary"));
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("evaluation authority is not followed by Result Summary");
	}

	@Test
	void reportCaseIdMustBeAnOpaqueOrdinalRatherThanIdentityBearingText() throws Exception {
		Fixture fixture = fixture(authority -> { });
		String corpus = Files.readString(fixture.inputs().corpus())
				.replace("\"case-1\"", "\"pilot-Example-Cafe-Central\"");
		Files.writeString(fixture.inputs().corpus(), corpus);

		assertThatThrownBy(() -> EvaluationRunProtocol.readCorpus(fixture.inputs().corpus()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("report case ID must match the opaque corpus ordinal");
	}

	@Test
	void reportCaseIdCannotEncodeTheProviderIdWithLeadingZeros() throws Exception {
		Fixture fixture = fixture(authority -> { });
		String corpus = Files.readString(fixture.inputs().corpus())
				.replace("\"case-1\"", "\"case-012345\"")
				.replace("\"123456\"", "\"12345\"");
		Files.writeString(fixture.inputs().corpus(), corpus);

		assertThatThrownBy(() -> EvaluationRunProtocol.readCorpus(fixture.inputs().corpus()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("report case ID must match the opaque corpus ordinal");
	}

	@Test
	void reviewedSourceManifestIncludesTheLiveRuntimeAndLauncherDependencies() {
		assertThat(EvaluationExecutionGate.executionSensitivePaths()).contains(
				"backend/build.gradle",
				"backend/gradlew",
				"backend/gradle/wrapper",
				"backend/settings.gradle",
				"backend/src/main/java/com/pinpop/modelinference/application/port/out",
				"backend/src/main/java/com/pinpop/modelinference/infrastructure/gemini/GeminiProtocol.java",
				"backend/src/main/java/com/pinpop/modelinference/infrastructure/schema/NetworkntModelOutputSchemaValidator.java",
				"backend/src/test/java/com/pinpop/placeenrichment/evaluation/core",
				"backend/src/test/java/com/pinpop/placeenrichment/evaluation/runner",
				"backend/src/test/resources/place-enrichment/search-llm-evaluation",
				"scripts/run-place-enrichment-search-llm-evaluation.sh",
				"scripts/harness/validate-executions.sh");
	}

	@Test
	void changingOnlyAGeminiRuntimeDependencyChangesTheReviewedSourceDigest() throws Exception {
		Path repository = Files.createDirectory(this.temporary.resolve("digest-repository"));
		Path helper = repository.resolve(
				"backend/src/main/java/com/pinpop/modelinference/infrastructure/gemini/"
						+ "GeminiProtocol.java");
		Files.createDirectories(helper.getParent());
		Files.writeString(helper, "final class GeminiProtocol { int version = 1; }\n");
		git(repository, "init", "-q");
		git(repository, "config", "user.name", "PinPop Test");
		git(repository, "config", "user.email", "pinpop-test@example.invalid");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "first");
		String first = EvaluationExecutionGate.GitRepositoryInspector.treeDigest(repository,
				"HEAD");

		Files.writeString(helper, "final class GeminiProtocol { int version = 2; }\n");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "second");
		String second = EvaluationExecutionGate.GitRepositoryInspector.treeDigest(repository,
				"HEAD");

		assertThat(second).isNotEqualTo(first);
	}

	@Test
	void insufficientAttemptBudgetRefusesBeforeAnyGatewayExists() throws Exception {
		Fixture fixture = fixture(authority -> authority.put("attemptBudgetUsd", 8));

		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("attempt budget is below the conservative maximum");
	}

	@Test
	void proFreeMaximumAndQuotaPassWithoutJudgePricingOrBinding() throws Exception {
		Fixture fixture = fixture(authority -> {
			authority.put("attemptBudgetUsd", 10);
			authority.put("availableCreditsUsd", 10);
			authority.put("callCap", 10);
		});
		EvaluationRunProtocol.Authority authority = gate().approve(fixture.inputs()).record().authority();
		assertThat(authority.requiredMaximumUsd()).isEqualByComparingTo("10");
		assertThat(authority.requiredCallCap()).isEqualTo(10);
		assertThat(authority.operations()).hasSize(4);
		assertThat(Files.readString(fixture.inputs().executionRecord()))
				.doesNotContain("JUDGE", "proInputUsd", "proOutputUsd");
	}

	@Test
	void successorRecordUsesItsOwnNamespaceAuthorityAndIntentFence() throws Exception {
		Fixture fixture = successorFixture();
		EvaluationExecutionGate.ApprovedRun approved = gate().approve(fixture.inputs());
		assertThat(approved.record().relativePath()).isEqualTo("docs/executions/"
				+ EvaluationRunProtocol.SUCCESSOR_FEATURE_SLUG + "/pilot-1.md");
		assertThat(approved.record().authority().artifactDigest())
				.isEqualTo(Search10ArtifactBundle.load().digest());

		String record = Files.readString(fixture.inputs().executionRecord());
		Files.writeString(fixture.inputs().executionRecord(), record.replace(
				EvaluationRunProtocol.SUCCESSOR_AUTHORITY_VERSION,
				EvaluationRunProtocol.AUTHORITY_VERSION));
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("evaluation authority version is invalid");
	}

	@Test
	void successorRetryOnlyAcceptsAPredecessorInItsOwnNamespace() throws Exception {
		Fixture fixture = successorFixture(authority -> {
			authority.put("attemptKind", "RETRY");
			authority.put("predecessorExecutionId", "pilot-primary");
			authority.put("priorSpendUsd", 4);
			authority.put("priorSpendUpperBoundUsd", 4);
		});
		Path predecessor = retryPredecessorRecord(fixture, new BigDecimal("4"));
		assertThat(gate().approve(withPredecessor(fixture.inputs(), predecessor))
				.retryPredecessor().executionId()).isEqualTo("pilot-primary");

		Path oldNamespace = fixture.inputs().repository().resolve("docs/executions/"
				+ EvaluationRunProtocol.FEATURE_SLUG + "/pilot-primary.md");
		Files.createDirectories(oldNamespace.getParent());
		Files.copy(predecessor, oldNamespace);
		assertThatThrownBy(() -> gate().approve(withPredecessor(fixture.inputs(), oldNamespace)))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("retry predecessor record path is invalid");
	}

	@Test
	void oldFeatureNamespaceAndOldAuthorityCannotAuthorizeTheNewRunner() throws Exception {
		Fixture fixture = fixture(authority -> { });
		String record = Files.readString(fixture.inputs().executionRecord());
		for (String old : java.util.List.of(EvaluationRunProtocol.LEGACY_FEATURE_SLUG,
				"place-enrichment-gemini-candidate-wire-compatibility",
				"place-enrichment-search-llm-evaluation",
				"place-enrichment-chat-review-evaluation")) {
			Files.writeString(fixture.inputs().executionRecord(), record.replace(
					"Feature slug: `" + EvaluationRunProtocol.FEATURE_SLUG + "`", "Feature slug: `" + old + "`"));
			assertThatThrownBy(() -> gate().approve(fixture.inputs()))
					.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
					.hasMessage("execution record feature is invalid");
		}
		for (String old : java.util.List.of(EvaluationRunProtocol.LEGACY_AUTHORITY_VERSION,
				"place-enrichment-gemini-candidate-wire-compatibility-run-authority.v1",
				"place-enrichment-search10-run-authority.v1",
				"place-enrichment-chat-review-run-authority.v1")) {
			Files.writeString(fixture.inputs().executionRecord(), record.replace(EvaluationRunProtocol.AUTHORITY_VERSION, old));
			assertThatThrownBy(() -> gate().approve(fixture.inputs()))
					.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
					.hasMessage("evaluation authority version is invalid");
		}
	}

	@Test
	void gitInspectorBindsExecutionAndCleanupToTheSuccessorReviewedSnapshot() throws Exception {
		Fixture fixture = fixture(authority -> { });
		Path repository = fixture.inputs().repository();
		Path runtime = repository.resolve("backend/src/test/java/com/pinpop/placeenrichment/evaluation/runner/Probe.java");
		Files.createDirectories(runtime.getParent());
		Files.writeString(runtime, "synthetic reviewed runtime\n");
		git(repository, "init", "-q");
		git(repository, "config", "user.name", "PinPop Test");
		git(repository, "config", "user.email", "pinpop-test@example.invalid");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "implement fixture");
		String implementation = gitScalar(repository, "rev-parse", "HEAD");
		Path spec = repository.resolve("docs/specs/features/" + EvaluationRunProtocol.FEATURE_SLUG + "/spec.md");
		Files.createDirectories(spec.getParent());
		Files.writeString(spec, "Status: Reviewed\nImplementation ref: " + implementation + "\n");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "review fixture");
		String closure = gitScalar(repository, "rev-parse", "HEAD");
		Path recordPath = fixture.inputs().executionRecord();
		Files.writeString(recordPath, Files.readString(recordPath).replace(RunnerTestFixtures.SHA, implementation)
				.replace("Spec ref: " + implementation, "Spec ref: " + closure));
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "approve fixture execution");
		git(repository, "update-ref", "refs/remotes/origin/develop", "HEAD");
		var record = EvaluationRunProtocol.readRecord(repository, recordPath);
		var inspector = new EvaluationExecutionGate.GitRepositoryInspector();

		assertThat(inspector.verify(repository, record, implementation).sourceDigest())
				.isEqualTo(EvaluationExecutionGate.GitRepositoryInspector.treeDigest(repository, implementation));
		inspector.verifyCleanup(repository, record);
		var staleSpec = new EvaluationRunProtocol.ParsedRecord(record.path(), record.relativePath(),
				record.executionId(), implementation, record.authority());
		assertThatThrownBy(() -> inspector.verify(repository, staleSpec, implementation))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class);
		Files.writeString(runtime, "changed runtime\n");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "change fixture runtime");
		git(repository, "update-ref", "refs/remotes/origin/develop", "HEAD");
		assertThatThrownBy(() -> inspector.verify(repository, record, implementation))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("execution-sensitive source differs from the Reviewed implementation");
		inspector.verifyCleanup(repository, record);
	}

	@Test
	void successorGitInspectorUsesTheNewReviewedSpecWithoutTheOldSpec() throws Exception {
		Fixture fixture = successorFixture();
		Path repository = fixture.inputs().repository();
		Path runtime = repository.resolve(
				"backend/src/test/java/com/pinpop/placeenrichment/evaluation/runner/Probe.java");
		Files.createDirectories(runtime.getParent());
		Files.writeString(runtime, "synthetic successor runtime\n");
		git(repository, "init", "-q");
		git(repository, "config", "user.name", "PinPop Test");
		git(repository, "config", "user.email", "pinpop-test@example.invalid");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "implement fixture");
		String implementation = gitScalar(repository, "rev-parse", "HEAD");
		Path spec = repository.resolve("docs/specs/features/"
				+ EvaluationRunProtocol.SUCCESSOR_FEATURE_SLUG + "/spec.md");
		Files.createDirectories(spec.getParent());
		Files.writeString(spec, "Status: Reviewed\nImplementation ref: " + implementation + "\n");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "review fixture");
		String closure = gitScalar(repository, "rev-parse", "HEAD");
		Path recordPath = fixture.inputs().executionRecord();
		Files.writeString(recordPath, Files.readString(recordPath)
				.replace(RunnerTestFixtures.SHA, implementation)
				.replace("Spec ref: " + implementation, "Spec ref: " + closure));
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "approve fixture execution");
		git(repository, "update-ref", "refs/remotes/origin/develop", "HEAD");
		var record = EvaluationRunProtocol.readRecord(repository, recordPath);
		var inspector = new EvaluationExecutionGate.GitRepositoryInspector();

		assertThat(inspector.verify(repository, record, implementation).sourceDigest())
				.isEqualTo(EvaluationExecutionGate.GitRepositoryInspector.treeDigest(
						repository, implementation));
	}

	@ParameterizedTest
	@ValueSource(strings = {"place-enrichment-search-selection-relaxation",
			"place-enrichment-conflict-priority-parking-repair",
			"place-enrichment-conflict-priority-evaluation", "place-enrichment-conflict-menu-evaluation"})
	void legacyPilotApprovalIsCleanupOnlyEvenAfterRunnerSourceChanges(String feature) throws Exception {
		boolean legacy = feature.equals(EvaluationRunProtocol.LEGACY_FEATURE_SLUG);
		Fixture fixture = legacy ? fixture(authority -> { }) : successorFixture();
		String currentFeature = legacy ? EvaluationRunProtocol.FEATURE_SLUG : EvaluationRunProtocol.SUCCESSOR_FEATURE_SLUG;
		String currentAuthority = legacy ? EvaluationRunProtocol.AUTHORITY_VERSION : EvaluationRunProtocol.SUCCESSOR_AUTHORITY_VERSION;
		Path repository = fixture.inputs().repository();
		Path runtime = repository.resolve(
				"backend/src/test/java/com/pinpop/placeenrichment/evaluation/runner/Probe.java");
		Files.createDirectories(runtime.getParent());
		Files.writeString(runtime, "reviewed source\n");
		git(repository, "init", "-q");
		git(repository, "config", "user.name", "PinPop Test");
		git(repository, "config", "user.email", "pinpop-test@example.invalid");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "implement legacy fixture");
		String implementation = gitScalar(repository, "rev-parse", "HEAD");
		Path spec = repository.resolve("docs/specs/features/"
				+ feature + "/spec.md");
		Files.createDirectories(spec.getParent());
		Files.writeString(spec, "Status: Reviewed\nImplementation ref: " + implementation + "\n");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "review legacy fixture");
		String closure = gitScalar(repository, "rev-parse", "HEAD");
		Path oldRecord = repository.resolve("docs/executions/"
				+ feature + "/pilot-002.md");
		Files.createDirectories(oldRecord.getParent());
		Files.writeString(oldRecord, Files.readString(fixture.inputs().executionRecord())
				.replace(currentFeature, feature)
				.replace(currentAuthority, feature + "-run-authority.v1")
				.replace("\n## Evaluation Authority\n", "\n    ## Evaluation Authority\n")
				.replace("pilot-1", "pilot-002")
				.replace(RunnerTestFixtures.SHA, implementation)
				.replace("Spec ref: " + implementation, "Spec ref: " + closure));
		Files.delete(fixture.inputs().executionRecord());
		git(repository, "add", "-A");
		git(repository, "commit", "-qm", "approve legacy fixture");
		git(repository, "update-ref", "refs/remotes/origin/develop", "HEAD");

		assertThatThrownBy(() -> EvaluationRunProtocol.readRecord(repository, oldRecord))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class);
		var cleanupRecord = EvaluationRunProtocol.readCleanupRecord(repository, oldRecord);
		var inspector = new EvaluationExecutionGate.GitRepositoryInspector();
		inspector.verifyCleanup(repository, cleanupRecord);
		Files.writeString(runtime, "new runner source\n");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "change runner source");
		git(repository, "update-ref", "refs/remotes/origin/develop", "HEAD");
		inspector.verifyCleanup(repository, cleanupRecord);
	}

	@Test
	void changedSourceArtifactsOrCorpusRefuseBeforeCredentialsAreRead() throws Exception {
		for (String key : java.util.List.of("runnerSourceDigest", "artifactDigest", "corpusDigest")) {
			Fixture fixture = fixture(authority -> authority.put(key, "f".repeat(64)));
			assertThatThrownBy(() -> gate().approve(fixture.inputs()))
					.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
					.hasMessageContaining("digest disagree");
		}
	}

	@Test
	void pilotBundleRequiresExplicitChatInputAndAccountRetentionApproval() throws Exception {
		Fixture fixture = fixture(authority -> {
			@SuppressWarnings("unchecked")
			Map<String, Object> terms = (Map<String, Object>) authority.get("terms");
			terms.put("chatReviewInputAndRetentionAllowed", false);
			authority.put("evidenceReview", Map.of("enabled", true, "sampleCap", 1,
					"byteCap", 65_536, "lifetimeSeconds", 3_600));
		});
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("chat review input and account retention are not approved");
	}

	@Test
	void unconfirmedCrossProviderTermsRefuseTheAttempt() throws Exception {
		Fixture fixture = fixture(authority -> {
			@SuppressWarnings("unchecked")
			Map<String, Object> terms = (Map<String, Object>) authority.get("terms");
			terms.put("crossProviderCombinationAllowed", false);
		});

		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("provider/privacy authority is not fully confirmed");
	}

	@Test
	void tamperedCanonicalEndpointIsRejectedWhileParsingTheRecord() throws Exception {
		Fixture fixture = fixture(authority -> {
			@SuppressWarnings("unchecked")
			Map<String, Object> operations = (Map<String, Object>) authority.get("operations");
			@SuppressWarnings("unchecked")
			Map<String, Object> search = (Map<String, Object>) operations.get("SEARCH");
			search.put("endpoint", "https://example.com/search");
		});

		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("operation identity or endpoint is not canonical");
	}

	@Test
	void zeroMaximumCostCannotAuthorizeAPaidProviderDispatch() throws Exception {
		Fixture fixture = fixture(authority -> {
			@SuppressWarnings("unchecked")
			Map<String, Object> operations = (Map<String, Object>) authority.get("operations");
			@SuppressWarnings("unchecked")
			Map<String, Object> search = (Map<String, Object>) operations.get("SEARCH");
			search.put("maximumUsdPerCall", 0);
		});

		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("maximumUsdPerCall is not a valid USD amount");
	}

	@Test
	void ancestorSymlinkCannotTunnelRawEvidenceIntoTheRepository() throws Exception {
		Fixture fixture = fixture(authority -> authority.put("evidenceReview", Map.of(
				"enabled", true, "sampleCap", 1, "byteCap", 65_536,
				"lifetimeSeconds", 3_600)));
		Path inside = Files.createDirectory(fixture.inputs().repository().resolve("raw-review"));
		Path aliasRoot = Files.createDirectory(this.temporary.resolve("outside-alias"));
		Path alias = Files.createSymbolicLink(aliasRoot.resolve("repository"),
				fixture.inputs().repository());
		Path tunneled = alias.resolve(fixture.inputs().repository().relativize(inside));
		EvaluationExecutionGate.Inputs inputs = new EvaluationExecutionGate.Inputs(
				fixture.inputs().repository(), fixture.inputs().executionRecord(),
				fixture.inputs().corpus(), fixture.inputs().reportDirectory(), null, null, null,
				tunneled, null, null, null, RunnerTestFixtures.credentials());

		assertThatThrownBy(() -> gate().approve(inputs))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("raw review directory must stay outside the repository");
	}

	@Test
	void retryRequiresTheMergedTerminalPredecessorReceiptAndExactPriorSpend() throws Exception {
		Fixture fixture = fixture(authority -> {
			authority.put("attemptKind", "RETRY");
			authority.put("predecessorExecutionId", "pilot-primary");
			authority.put("priorSpendUsd", 4);
			authority.put("priorSpendUpperBoundUsd", 4);
		});
		Path predecessor = retryPredecessorRecord(fixture, new BigDecimal("4"));
		EvaluationExecutionGate.Inputs approvedInputs = withPredecessor(fixture.inputs(), predecessor);

		EvaluationExecutionGate.ApprovedRun approved = gate().approve(approvedInputs);
		assertThat(approved.record().authority().priorSpendUsd()).isEqualByComparingTo("4");
		assertThat(approved.retryPredecessor().knownActualLowerBoundUsd())
				.isEqualByComparingTo("4");
		assertThat(approved.retryPredecessor().primarySpendUsd()).isEqualByComparingTo("4");
		assertThat(approved.retryPredecessor().retrySpendUsd()).isZero();
		assertThatThrownBy(() -> gate().approve(fixture.inputs()))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("retry predecessor record is required");

		Files.delete(predecessor);
		retryPredecessorRecord(fixture, new BigDecimal("3"));
		assertThatThrownBy(() -> gate().approve(approvedInputs))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("retry prior upper bound disagrees with predecessor receipt");
	}

	@Test
	void gitInspectorAcceptsACanonicalMergedFailedRetryPredecessor() throws Exception {
		Fixture fixture = fixture(authority -> {
			authority.put("attemptKind", "RETRY");
			authority.put("predecessorExecutionId", "pilot-primary");
			authority.put("priorSpendUsd", 4);
			authority.put("priorSpendUpperBoundUsd", 4);
		});
		Path repository = fixture.inputs().repository();
		Path predecessor = fixture.inputs().executionRecord().getParent()
				.resolve("pilot-primary.md");
		Files.writeString(predecessor, """
				# Execution: pilot-primary

				Status: Approved
				Execution ID: `pilot-primary`
				Execution approval: Approved
				""");
		git(repository, "init", "-q");
		git(repository, "config", "user.name", "PinPop Test");
		git(repository, "config", "user.email", "pinpop-test@example.invalid");
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "approve predecessor");
		String approvalCommit = gitScalar(repository, "rev-parse", "HEAD");
		retryPredecessorRecord(fixture, new BigDecimal("4"), approvalCommit);
		git(repository, "add", "--", ".");
		git(repository, "commit", "-qm", "record failed predecessor");

		EvaluationRunProtocol.ParsedRecord retry = EvaluationRunProtocol.readRecord(
				repository, fixture.inputs().executionRecord());
		new EvaluationExecutionGate.GitRepositoryInspector()
				.verifyRetryPredecessor(repository, predecessor, retry);
	}

	@Test
	void researchBaselineMustMatchTheApprovedProducerBoundContentDigest() throws Exception {
		Fixture fixture = fixture(authority -> { });
		EvaluationRunProtocol.Corpus corpus = EvaluationRunProtocol.readCorpus(
				fixture.inputs().corpus());
		Path baseline = fixture.inputs().corpus().getParent().resolve("research-baseline.json");
		Map<String, Object> baselineValue = new LinkedHashMap<>();
		baselineValue.put("schemaVersion", EvaluationRunProtocol.BASELINE_VERSION);
		baselineValue.put("producerExecutionId", "research-baseline-1");
		baselineValue.put("producerImplementationRef", RunnerTestFixtures.SHA);
		baselineValue.put("artifactDigest", Search10ArtifactBundle.load().digest());
		baselineValue.put("corpusDigest", corpus.digest());
		baselineValue.put("profileVersion", EvaluationReport.COMPARABLE_RESEARCH_PROFILE);
		baselineValue.put("pricingBasisDigest", RunnerTestFixtures.DIGEST);
		baselineValue.put("costUsd", 5);
		byte[] baselineBytes = (JSON.writeValueAsString(baselineValue) + "\n")
				.getBytes(StandardCharsets.UTF_8);
		Files.write(baseline, baselineBytes);
		Map<String, Object> binding = new LinkedHashMap<>(baselineValue);
		binding.remove("schemaVersion");
		binding.put("contentDigest", EvaluationRunProtocol.sha256(baselineBytes));
		Path producer = producerRecord(fixture.inputs().repository(), binding);
		String record = Files.readString(fixture.inputs().executionRecord());
		String boundRecord = record.replace("\"researchBaseline\":null",
				"\"researchBaseline\":" + JSON.writeValueAsString(binding));
		assertThat(boundRecord).isNotEqualTo(record);
		Files.writeString(fixture.inputs().executionRecord(), boundRecord);
		EvaluationExecutionGate.Inputs inputs = new EvaluationExecutionGate.Inputs(
				fixture.inputs().repository(), fixture.inputs().executionRecord(),
				fixture.inputs().corpus(), fixture.inputs().reportDirectory(), null, baseline,
				producer, null, null, null, null, RunnerTestFixtures.credentials());

		assertThat(gate().approve(inputs).researchBaseline().costUsd()).isEqualByComparingTo("5");
		EvaluationExecutionGate.Inputs missingProducer = new EvaluationExecutionGate.Inputs(
				fixture.inputs().repository(), fixture.inputs().executionRecord(),
				fixture.inputs().corpus(), fixture.inputs().reportDirectory(), null, baseline,
				null, null, null, null, null, RunnerTestFixtures.credentials());
		assertThatThrownBy(() -> gate().approve(missingProducer))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("Research baseline producer record is required");
		Files.writeString(baseline, "tampered", java.nio.file.StandardOpenOption.APPEND);
		assertThatThrownBy(() -> gate().approve(inputs))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("Research baseline content digest disagrees with approval");
	}

	private Path producerRecord(Path repository, Map<String, Object> binding) throws Exception {
		Path directory = repository.resolve("docs/executions/research-baseline-producer");
		Files.createDirectories(directory);
		Path producer = directory.resolve("research-baseline-1.md");
		Map<String, Object> receipt = new LinkedHashMap<>(binding);
		receipt.put("schemaVersion", EvaluationRunProtocol.BASELINE_PRODUCER_VERSION);
		String markdown = """
				# Execution: research-baseline-1

				Status: Executed
				Execution ID: `research-baseline-1`
				Execution approval: Approved
				Approval commit: %s
				Exit code: 0
				Result: Pass

				## Result Summary

				```json
				%s
				```
				""".formatted(RunnerTestFixtures.SHA, JSON.writeValueAsString(receipt));
		Files.writeString(producer, markdown);
		return producer;
	}

	private Path retryPredecessorRecord(Fixture fixture, BigDecimal charged) throws Exception {
		return retryPredecessorRecord(fixture, charged, RunnerTestFixtures.SHA);
	}

	private Path retryPredecessorRecord(Fixture fixture, BigDecimal charged,
			String approvalCommit) throws Exception {
		EvaluationRunProtocol.ParsedRecord retry = EvaluationRunProtocol.readRecord(
				fixture.inputs().repository(), fixture.inputs().executionRecord());
		EvaluationRunProtocol.Authority authority = retry.authority();
		Path predecessor = fixture.inputs().executionRecord().getParent()
				.resolve("pilot-primary.md");
		Map<String, Object> receipt = new LinkedHashMap<>();
		receipt.put("schemaVersion", EvaluationRunProtocol.RETRY_PREDECESSOR_VERSION);
		receipt.put("executionId", "pilot-primary");
		receipt.put("phase", authority.phase().name());
		receipt.put("attemptKind", "PRIMARY");
		receipt.put("reviewedImplementationRef", authority.reviewedImplementationRef());
		receipt.put("artifactDigest", authority.artifactDigest());
		receipt.put("corpusDigest", authority.corpusDigest());
		receipt.put("pricingBasisDigest", authority.pricing().basisDigest());
		receipt.put("reportDigest", RunnerTestFixtures.DIGEST);
		receipt.put("costKind", "ACTUAL");
		receipt.put("chargedUsd", charged);
		receipt.put("knownActualLowerBoundUsd", charged);
		receipt.put("primarySpendUsd", charged);
		receipt.put("retrySpendUsd", 0);
		String markdown = """
				# Execution: pilot-primary

				Status: Failed
				Feature slug: `%s`
				Execution ID: `pilot-primary`
				Execution approval: Approved
				Approval commit: %s
				Exit code: 2
				Result: Fail

				## Result Summary

				```json
				%s
				```
				""".formatted(retry.relativePath().startsWith("docs/executions/"
						+ EvaluationRunProtocol.SUCCESSOR_FEATURE_SLUG + "/")
							? EvaluationRunProtocol.SUCCESSOR_FEATURE_SLUG
							: EvaluationRunProtocol.FEATURE_SLUG,
				approvalCommit, JSON.writeValueAsString(receipt));
		Files.writeString(predecessor, markdown);
		return predecessor;
	}

	private static EvaluationExecutionGate.Inputs withPredecessor(
			EvaluationExecutionGate.Inputs value, Path predecessor) {
		return new EvaluationExecutionGate.Inputs(value.repository(), value.executionRecord(),
				value.corpus(), value.reportDirectory(), predecessor, value.researchBaseline(),
				value.researchBaselineProducerRecord(), value.reviewDirectory(),
				value.pilotReport(), value.pilotCorpus(), value.pilotCleanupReceipt(),
				value.environment());
	}

	private EvaluationExecutionGate gate() {
		return new EvaluationExecutionGate(Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC),
				(repository, record, implementation) -> new EvaluationExecutionGate.VerifiedRepository(
						RunnerTestFixtures.SHA, RunnerTestFixtures.DIGEST));
	}

	private Fixture fixture(java.util.function.Consumer<Map<String, Object>> mutate)
			throws Exception {
		Path repository = Files.createTempDirectory(this.temporary, "repository-");
		Path records = repository.resolve("docs/executions/"
				+ EvaluationRunProtocol.FEATURE_SLUG);
		Files.createDirectories(records);
		Path external = Files.createTempDirectory(this.temporary, "external-");
		Path report = Files.createDirectory(external.resolve("report"));
		Path corpus = external.resolve("corpus.json");
		Map<String, Object> corpusJson = new LinkedHashMap<>();
		corpusJson.put("schemaVersion", EvaluationRunProtocol.CORPUS_VERSION);
		corpusJson.put("phase", "PILOT");
		Map<String, Object> caseValue = new LinkedHashMap<>();
		caseValue.put("reportCaseId", "case-1");
		caseValue.put("providerPlaceId", "123456");
		caseValue.put("name", "Example Cafe Central");
		caseValue.put("branchName", null);
		caseValue.put("roadAddress", "1 Example-ro");
		caseValue.put("lotAddress", "1 Example-dong");
		caseValue.put("category", "Cafe");
		caseValue.put("observedAt", RunnerTestFixtures.NOW.toString());
		corpusJson.put("cases", java.util.List.of(caseValue));
		byte[] corpusBytes = (JSON.writeValueAsString(corpusJson) + "\n")
				.getBytes(StandardCharsets.UTF_8);
		Files.write(corpus, corpusBytes);

		Map<String, Object> authority = authority(
				EvaluationRunProtocol.sha256(corpusBytes));
		mutate.accept(authority);
		Path record = records.resolve("pilot-1.md");
		String markdown = """
				Execution ID: `pilot-1`
				Status: Approved
				Execution approval: Approved
				Feature slug: `%s`
				Spec ref: %s
				Execution command: bash scripts/run-place-enrichment-search-llm-evaluation.sh docs/executions/%s/pilot-1.md

				## Evaluation Authority

				```json
				%s
				```

				## Result Summary

				Pending until execution.
				""".formatted(EvaluationRunProtocol.FEATURE_SLUG, RunnerTestFixtures.SHA,
				EvaluationRunProtocol.FEATURE_SLUG, JSON.writeValueAsString(authority));
		Files.writeString(record, markdown);
		return new Fixture(new EvaluationExecutionGate.Inputs(repository, record, corpus, report,
				null, null, null, null, null, null, null, RunnerTestFixtures.credentials()));
	}

	private Fixture successorFixture() throws Exception {
		return successorFixture(authority -> { });
	}

	@SuppressWarnings("unchecked")
	private Fixture repairFixture(java.util.function.Consumer<Map<String, Object>> mutate) throws Exception {
		Fixture original = mapFirstFixture(authority -> {
			var operations = (Map<String, Object>) authority.get("operations");
			((Map<String, Object>) operations.get("SEARCH")).put("timeoutMillis", 8_000);
			for (String operation : java.util.List.of("BASIC_EXTRACT", "ADVANCED_EXTRACT"))
				((Map<String, Object>) operations.get(operation)).put("timeoutMillis", 10_000);
			var binding = EvaluationRunProtocol.expectedBinding(EvaluationRunProtocol.Operation.MAP_EXTRACT,
					java.time.Duration.ofSeconds(60), BigDecimal.ONE);
			operations.put("MAP_EXTRACT", new LinkedHashMap<>(Map.of("provider", binding.provider(),
					"operation", binding.operation(), "identity", binding.identity(), "endpoint", binding.endpoint().toString(),
					"timeoutMillis", binding.timeout().toMillis(), "maximumUsdPerCall", binding.maximumUsdPerCall())));
			mutate.accept(authority);
		});
		Path old = original.inputs().executionRecord();
		Path directory = original.inputs().repository().resolve("docs/executions/" + EvaluationRunProtocol.MAP_REPAIR_FEATURE_SLUG);
		Files.createDirectories(directory);
		Path record = directory.resolve("pilot-1.md");
		Files.writeString(record, Files.readString(old).replace(EvaluationRunProtocol.MAP_FIRST_FEATURE_SLUG,
				EvaluationRunProtocol.MAP_REPAIR_FEATURE_SLUG).replace(EvaluationRunProtocol.MAP_FIRST_AUTHORITY_VERSION,
				EvaluationRunProtocol.MAP_REPAIR_AUTHORITY_VERSION));
		Files.delete(old);
		var value = original.inputs();
		return new Fixture(new EvaluationExecutionGate.Inputs(value.repository(), record, value.corpus(), value.reportDirectory(),
				value.retryPredecessorRecord(), value.researchBaseline(), value.researchBaselineProducerRecord(), value.reviewDirectory(),
				value.pilotReport(), value.pilotCorpus(), value.pilotCleanupReceipt(), value.environment()));
	}

	private Fixture mapFirstFixture(java.util.function.Consumer<Map<String, Object>> mutate) throws Exception {
		Fixture original = fixture(authority -> {
			authority.put("artifactDigest", com.pinpop.placeenrichment.evaluation.core.MapFirstArtifactBundle.load().digest());
			authority.put("attemptBudgetUsd", 15); authority.put("availableCreditsUsd", 15); authority.put("callCap", 15);
			mutate.accept(authority);
		});
		Path oldRecord = original.inputs().executionRecord();
		Path directory = original.inputs().repository().resolve("docs/executions/" + EvaluationRunProtocol.MAP_FIRST_FEATURE_SLUG);
		Files.createDirectories(directory);
		Path record = directory.resolve("pilot-1.md");
		Files.writeString(record, Files.readString(oldRecord).replace(EvaluationRunProtocol.FEATURE_SLUG,
				EvaluationRunProtocol.MAP_FIRST_FEATURE_SLUG).replace(EvaluationRunProtocol.AUTHORITY_VERSION,
				EvaluationRunProtocol.MAP_FIRST_AUTHORITY_VERSION).replace("## Evaluation Authority", "## Intent"));
		Files.delete(oldRecord);
		var value = original.inputs();
		return new Fixture(new EvaluationExecutionGate.Inputs(value.repository(), record, value.corpus(), value.reportDirectory(),
				value.retryPredecessorRecord(), value.researchBaseline(), value.researchBaselineProducerRecord(), value.reviewDirectory(),
				value.pilotReport(), value.pilotCorpus(), value.pilotCleanupReceipt(), value.environment()));
	}

	private Fixture successorFixture(java.util.function.Consumer<Map<String, Object>> mutate)
			throws Exception {
		Fixture original = fixture(mutate);
		Path oldRecord = original.inputs().executionRecord();
		Path newDirectory = original.inputs().repository().resolve("docs/executions/"
				+ EvaluationRunProtocol.SUCCESSOR_FEATURE_SLUG);
		Files.createDirectories(newDirectory);
		Path newRecord = newDirectory.resolve("pilot-1.md");
		Files.writeString(newRecord, Files.readString(oldRecord)
				.replace(EvaluationRunProtocol.FEATURE_SLUG,
						EvaluationRunProtocol.SUCCESSOR_FEATURE_SLUG)
				.replace(EvaluationRunProtocol.AUTHORITY_VERSION,
						EvaluationRunProtocol.SUCCESSOR_AUTHORITY_VERSION)
				.replace("## Evaluation Authority", "## Intent"));
		Files.delete(oldRecord);
		EvaluationExecutionGate.Inputs inputs = original.inputs();
		return new Fixture(new EvaluationExecutionGate.Inputs(inputs.repository(), newRecord,
				inputs.corpus(), inputs.reportDirectory(), inputs.retryPredecessorRecord(),
				inputs.researchBaseline(), inputs.researchBaselineProducerRecord(),
				inputs.reviewDirectory(), inputs.pilotReport(), inputs.pilotCorpus(),
				inputs.pilotCleanupReceipt(), inputs.environment()));
	}

	private static Map<String, Object> authority(String corpusDigest) {
		Map<String, Object> operations = new LinkedHashMap<>();
		for (EvaluationRunProtocol.Operation operation : EvaluationRunProtocol.legacyOperations()) {
			EvaluationRunProtocol.OperationBinding binding = EvaluationRunProtocol.expectedBinding(
					operation, java.time.Duration.ofSeconds(30), BigDecimal.ONE);
			operations.put(operation.name(), new LinkedHashMap<>(Map.of(
					"provider", binding.provider(), "operation", binding.operation(),
					"identity", binding.identity(), "endpoint", binding.endpoint().toString(),
					"timeoutMillis", binding.timeout().toMillis(),
					"maximumUsdPerCall", binding.maximumUsdPerCall())));
		}
		Map<String, Object> terms = new LinkedHashMap<>();
		terms.put("providerAuthorityConfirmed", true);
		terms.put("modelInputAllowed", true);
		terms.put("crossProviderCombinationAllowed", true);
		terms.put("retentionReviewed", true);
		terms.put("dataUseReviewed", true);
		terms.put("zdrReviewed", true);
		terms.put("chatReviewInputAndRetentionAllowed", true);
		Map<String, Object> value = new LinkedHashMap<>();
		value.put("schemaVersion", EvaluationRunProtocol.AUTHORITY_VERSION);
		value.put("phase", "PILOT");
		value.put("attemptKind", "PRIMARY");
		value.put("reviewedImplementationRef", RunnerTestFixtures.SHA);
		value.put("runnerSourceDigest", RunnerTestFixtures.DIGEST);
		value.put("artifactDigest", Search10ArtifactBundle.load().digest());
		value.put("corpusDigest", corpusDigest);
		value.put("caseCount", 1);
		value.put("operations", operations);
		value.put("tavilyCredentialRef", "TAVILY_API_KEY");
		value.put("geminiCredentialRef", "GEMINI_API_KEY");
		value.put("terms", terms);
		value.put("pricing", Map.of(
				"observedAt", RunnerTestFixtures.NOW.minusSeconds(60).toString(),
				"validUntil", RunnerTestFixtures.NOW.plusSeconds(3600).toString(),
				"currency", "USD", "basisDigest", RunnerTestFixtures.DIGEST,
				"tavilyUsdPerCredit", 0.01, "flashInputUsdPerMillionTokens", 0.1,
				"flashOutputUsdPerMillionTokens", 0.2));
		value.put("attemptBudgetUsd", 10);
		value.put("availableCreditsUsd", 10);
		value.put("callCap", 10);
		value.put("operationalTimeoutSeconds", 300);
		value.put("predecessorExecutionId", null);
		value.put("priorSpendUsd", null);
		value.put("priorSpendUpperBoundUsd", null);
		value.put("researchBaseline", null);
		value.put("evidenceReview", Map.of("enabled", false, "sampleCap", 0,
				"byteCap", 0, "lifetimeSeconds", 0));
		value.put("pilotReportDigest", null);
		value.put("pilotApprovalReference", null);
		value.put("pilotReviewCleanupDigest", null);
		return value;
	}

	private static void git(Path repository, String... arguments) throws Exception {
		gitOutput(repository, arguments);
	}

	private static String gitScalar(Path repository, String... arguments) throws Exception {
		return new String(gitOutput(repository, arguments), StandardCharsets.UTF_8).strip();
	}

	private static byte[] gitOutput(Path repository, String... arguments) throws Exception {
		java.util.List<String> command = new java.util.ArrayList<>();
		command.add(Files.isExecutable(Path.of("/usr/bin/git")) ? "/usr/bin/git" : "git");
		command.add("-C");
		command.add(repository.toString());
		command.addAll(java.util.List.of(arguments));
		Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		byte[] output = process.getInputStream().readAllBytes();
		if (process.waitFor() != 0) {
			throw new AssertionError("git fixture failed: "
					+ new String(output, StandardCharsets.UTF_8));
		}
		return output;
	}

	private record Fixture(EvaluationExecutionGate.Inputs inputs) { }
}
