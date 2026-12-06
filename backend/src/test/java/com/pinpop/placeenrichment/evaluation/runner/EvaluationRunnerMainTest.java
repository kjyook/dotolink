package com.pinpop.placeenrichment.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EvaluationRunnerMainTest {

	@TempDir Path temporary;

	@Test
	void approvalRefusalRemainsAZeroCallPreflightRejection() throws Exception {
		AtomicInteger prepared = new AtomicInteger();
		int exit = EvaluationRunnerMain.run(environment(), inputs -> {
			throw new EvaluationExecutionGate.GateFailure("approval missing");
		}, approved -> { prepared.incrementAndGet(); throw new AssertionError(); });

		assertThat(exit).isEqualTo(3);
		assertThat(prepared).hasValue(0);
		assertThat(read("rejection.json").path("providerCalls").intValue()).isZero();
		assertThat(this.temporary.resolve("failure.json")).doesNotExist();
	}

	@Test
	void preparationFailureBeforeExecuteDoesNotInventProviderCalls() throws Exception {
		var approved = RunnerTestFixtures.approved(this.temporary, 1);
		int exit = EvaluationRunnerMain.run(environment(), inputs -> approved, value -> {
			throw new EvaluationReport.ReportFailure("bundle preparation failed");
		});

		assertThat(exit).isEqualTo(4);
		assertThat(read("rejection.json").path("providerCalls").intValue()).isZero();
	}

	@ParameterizedTest
	@MethodSource("finalizationFailures")
	void everyPostExecutionExceptionPreservesKnownCallsAndCost(RuntimeException failure)
			throws Exception {
		var approved = RunnerTestFixtures.approved(this.temporary, 1);
		int exit = EvaluationRunnerMain.run(environment(), inputs -> approved,
				value -> session(approved, Optional.of(new BigDecimal("0.25")), failure));

		assertThat(exit).isEqualTo(4);
		JsonNode receipt = read("failure.json");
		assertThat(receipt.path("status").stringValue()).isEqualTo("FAILED");
		assertThat(receipt.path("providerCalls").intValue()).isEqualTo(1);
		assertThat(receipt.path("usageUncertain").booleanValue()).isFalse();
		assertThat(receipt.path("cost").path("kind").stringValue()).isEqualTo("ACTUAL");
		assertThat(receipt.path("cost").path("chargedUsd").stringValue()).isEqualTo("0.25");
		assertThat(Files.readString(this.temporary.resolve("failure.json")))
				.doesNotContain("Example Cafe Central", "tavily-secret", "gemini-secret",
						"provider raw payload");
		assertThat(this.temporary.resolve("rejection.json")).doesNotExist();
		assertThat(this.temporary.resolve(EvaluationReport.JSON_FILE)).doesNotExist();
	}

	@Test
	void missingUsageKeepsThePerCallConservativeChargeAfterFinalizationFailure()
			throws Exception {
		var approved = RunnerTestFixtures.approved(this.temporary, 1);
		EvaluationRunnerMain.run(environment(), inputs -> approved,
				value -> session(approved, Optional.empty(), new IllegalStateException()));

		JsonNode receipt = read("failure.json");
		assertThat(receipt.path("providerCalls").intValue()).isEqualTo(1);
		assertThat(receipt.path("usageUncertain").booleanValue()).isTrue();
		assertThat(receipt.path("cost").path("kind").stringValue())
				.isEqualTo("CONSERVATIVE_UPPER_BOUND");
		assertThat(receipt.path("cost").path("chargedUsd").stringValue()).isEqualTo("1");
	}

	@Test
	void executionFailureWithoutAResultUsesUnknownCallsAndTheApprovedAttemptMaximum()
			throws Exception {
		var approved = RunnerTestFixtures.approved(this.temporary, 1);
		int exit = EvaluationRunnerMain.run(environment(), inputs -> approved,
				value -> new EvaluationRunnerMain.PreparedSession() {
					@Override public EvaluationRunner.RunResult execute() {
						runFake(approved, Optional.of(new BigDecimal("0.25")));
						throw new EvaluationRunProtocol.ProtocolFailure("provider raw payload");
					}
					@Override public void finish(EvaluationRunner.RunResult result) {
						throw new AssertionError("failed execute must not finish");
					}
				});

		assertThat(exit).isEqualTo(4);
		JsonNode receipt = read("failure.json");
		assertThat(receipt.path("providerCalls").isNull()).isTrue();
		assertThat(receipt.path("usageUncertain").booleanValue()).isTrue();
		assertThat(receipt.path("cost").path("kind").stringValue())
				.isEqualTo("CONSERVATIVE_UPPER_BOUND");
		assertThat(receipt.path("cost").path("chargedUsd").stringValue()).isEqualTo("10");
		assertThat(this.temporary.resolve("rejection.json")).doesNotExist();
	}

	@Test
	void failedHumanReportCannotLeaveACompleteMachineReceipt() throws Exception {
		var approved = RunnerTestFixtures.approved(this.temporary, 1);
		Files.createDirectory(this.temporary.resolve(EvaluationReport.HUMAN_FILE));
		int exit = EvaluationRunnerMain.run(environment(), inputs -> approved,
				value -> session(approved, Optional.of(new BigDecimal("0.25")), null));

		assertThat(exit).isEqualTo(4);
		assertThat(this.temporary.resolve(EvaluationReport.JSON_FILE)).doesNotExist();
		assertThat(read("failure.json").path("providerCalls").intValue()).isEqualTo(1);
	}

	@Test
	void unavailableFailureStorageIsExplicitAndKeepsSanitizedCostInTheConsole()
			throws Exception {
		var approved = RunnerTestFixtures.approved(this.temporary, 1);
		Files.createDirectory(this.temporary.resolve("failure.json"));
		ByteArrayOutputStream errors = new ByteArrayOutputStream();
		PrintStream original = System.err;
		int exit;
		try (PrintStream capture = new PrintStream(errors, true, StandardCharsets.UTF_8)) {
			System.setErr(capture);
			try {
				exit = EvaluationRunnerMain.run(environment(), inputs -> approved,
						value -> session(approved, Optional.of(new BigDecimal("0.25")),
								new IllegalStateException("provider raw payload tavily-secret")));
			}
			finally { System.setErr(original); }
		}

		assertThat(exit).isEqualTo(4);
		assertThat(errors.toString(StandardCharsets.UTF_8))
				.contains("failure receipt not written", "providerCalls=1", "costUsd=0.25")
				.doesNotContain("provider raw payload", "tavily-secret", "before provider calls");
		assertThat(this.temporary.resolve("rejection.json")).doesNotExist();
	}

	@Test
	void successfulFinalizationStillWritesTheNormalSanitizedCompletionReceipt() throws Exception {
		var approved = RunnerTestFixtures.approved(this.temporary, 1);
		int exit = EvaluationRunnerMain.run(environment(), inputs -> approved,
				value -> session(approved, Optional.of(new BigDecimal("0.25")), null));

		assertThat(exit).isZero();
		assertThat(EvaluationReport.readReceipt(Files.readAllBytes(
				this.temporary.resolve(EvaluationReport.JSON_FILE))).completed()).isTrue();
		assertThat(this.temporary.resolve("failure.json")).doesNotExist();
	}

	private Map<String, String> environment() {
		return Map.of("PINPOP_EVALUATION_RECORD", this.temporary.resolve("record.md").toString(),
				"PINPOP_EVALUATION_CORPUS", this.temporary.resolve("corpus.json").toString(),
				"PINPOP_EVALUATION_REPORT_DIRECTORY", this.temporary.toString());
	}

	private JsonNode read(String file) throws Exception {
		return JsonMapper.builder().build().readTree(Files.readString(this.temporary.resolve(file)));
	}

	private static Stream<RuntimeException> finalizationFailures() {
		return Stream.of(new IllegalStateException("provider raw payload"),
				new EvaluationReport.ReportFailure("report failure"),
				new EvaluationExecutionGate.GateFailure("late gate failure"),
				new EvaluationRunProtocol.ProtocolFailure("late protocol failure"));
	}

	private static EvaluationRunnerMain.PreparedSession session(
			EvaluationExecutionGate.ApprovedRun approved, Optional<BigDecimal> cost,
			RuntimeException failure) {
		return new EvaluationRunnerMain.PreparedSession() {
			@Override public EvaluationRunner.RunResult execute() { return runFake(approved, cost); }
			@Override public void finish(EvaluationRunner.RunResult result) {
				if (failure != null) throw failure;
				EvaluationReport.write(approved, result, null);
			}
		};
	}

	private static EvaluationRunner.RunResult runFake(EvaluationExecutionGate.ApprovedRun approved,
			Optional<BigDecimal> cost) {
		return new EvaluationRunner(new StaticTime()).run(approved, new EvaluationRunner.Gateway() {
			@Override public Search10EvaluationContract.SearchAcquisition search(
					Search10EvaluationContract.TargetProfile target, EvaluationRunner.DispatchControl control) {
				return control.dispatch(EvaluationRunner.Stage.SEARCH, EvaluationRunProtocol.Operation.SEARCH,
						approved.record().authority().operations().get(EvaluationRunProtocol.Operation.SEARCH),
						timeout -> EvaluationRunner.DispatchReply.success(new Search10EvaluationContract.SearchAcquisition(
								Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
								List.of(), null, 2), cost));
			}
			@Override public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
					EvaluationRunner.DispatchControl control) { throw new AssertionError(); }
			@Override public Search10ExtractContract.AdvancedReply advancedExtract(URI url,
					EvaluationRunner.DispatchControl control) { throw new AssertionError(); }
			@Override public EvaluationCandidateAdapter.ModelResponse flash(
					EvaluationCandidateAdapter.Invocation invocation,
					EvaluationRunner.DispatchControl control) { throw new AssertionError(); }
		}, EvaluationRunner.EvidenceReviewBundle.none());
	}

	private static final class StaticTime implements EvaluationRunner.RuntimeTime {
		@Override public Instant now() { return RunnerTestFixtures.NOW; }
		@Override public long nanoTime() { return 0; }
		@Override public void await(Duration duration) { }
	}
}
