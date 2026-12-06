package com.pinpop.placeenrichment.evaluation.runner;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;

/** Explicit cleanup entry point for one approved Pilot raw-review bundle. */
public final class EvaluationEvidenceCleanupMain {

	private EvaluationEvidenceCleanupMain() { }

	public static void main(String[] arguments) {
		int exit = run(System.getenv(), Clock.systemUTC());
		if (exit != 0) System.exit(exit);
	}

	static int run(Map<String, String> environment, Clock clock) {
		try {
			Path repository = EvaluationExecutionGate.resolvedPath(Path.of(""), "repository");
			Path recordPath = required(environment, "PINPOP_EVALUATION_RECORD");
			Path reviewDirectory = EvaluationExecutionGate.resolvedPath(
					required(environment, "PINPOP_EVALUATION_REVIEW_DIRECTORY"),
					"raw review directory");
			Path receipt = EvaluationExecutionGate.resolvedPath(
					required(environment, "PINPOP_EVALUATION_CLEANUP_RECEIPT"),
					"cleanup receipt");
			if (!EvaluationExecutionGate.pathIsOutside(repository, reviewDirectory,
					"raw review directory")
					|| !EvaluationExecutionGate.pathIsOutside(repository, receipt,
							"cleanup receipt")
					|| receipt.startsWith(reviewDirectory))
				throw new EvaluationExecutionGate.GateFailure(
						"cleanup inputs must stay outside repository and bundle directory");
			EvaluationRunProtocol.ParsedRecord record =
					EvaluationRunProtocol.readCleanupRecord(repository, recordPath);
			new EvaluationExecutionGate.GitRepositoryInspector().verifyCleanup(repository, record);
			if (record.authority().phase() != EvaluationRunProtocol.Phase.PILOT
					|| !record.authority().evidenceReview().enabled())
				throw new EvaluationExecutionGate.GateFailure(
						"execution record does not approve a Pilot review bundle");
			String decision = environment.get("PINPOP_EVALUATION_REVIEW_COMPLETE");
			if (!"true".equals(decision) && !"false".equals(decision))
				throw new EvaluationExecutionGate.GateFailure(
						"PINPOP_EVALUATION_REVIEW_COMPLETE must be true or false");
			EvaluationEvidenceReviewBundle.cleanup(reviewDirectory, receipt,
					Boolean.parseBoolean(decision), clock, record.executionId(),
					record.authority().evidenceReview());
			System.out.println("approved Pilot review bundle cleaned; receipt written");
			return 0;
		}
		catch (RuntimeException failure) {
			System.err.println("Pilot review bundle cleanup refused");
			return 3;
		}
	}

	private static Path required(Map<String, String> environment, String key) {
		String value = environment.get(key);
		if (value == null || value.isBlank())
			throw new EvaluationExecutionGate.GateFailure(key + " is required");
		try { return Path.of(value); }
		catch (RuntimeException failure) {
			throw new EvaluationExecutionGate.GateFailure(key + " is invalid");
		}
	}
}
