package com.pinpop.placeenrichment.evaluation.runner;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

/** Explicit live entry point. Standard test/build tasks never select this class. */
public final class EvaluationRunnerMain {

	private EvaluationRunnerMain() {
	}

	public static void main(String[] arguments) {
		int exit = run(System.getenv());
		if (exit != 0) System.exit(exit);
	}

	static int run(Map<String, String> environment) {
		return run(environment, EvaluationExecutionGate.production()::approve,
				EvaluationRunnerMain::prepare);
	}

	static int run(Map<String, String> environment,
			Function<EvaluationExecutionGate.Inputs, EvaluationExecutionGate.ApprovedRun> approver,
			Function<EvaluationExecutionGate.ApprovedRun, PreparedSession> prepare) {
		Path repository = Path.of("").toAbsolutePath().normalize();
		Path reportDirectory = null;
		EvaluationExecutionGate.ApprovedRun approved = null;
		EvaluationRunner.RunResult result = null;
		boolean executionStarted = false;
		try {
			reportDirectory = path(environment, "PINPOP_EVALUATION_REPORT_DIRECTORY");
			EvaluationExecutionGate.Inputs inputs = new EvaluationExecutionGate.Inputs(
					repository,
					requiredPath(environment, "PINPOP_EVALUATION_RECORD"),
					requiredPath(environment, "PINPOP_EVALUATION_CORPUS"),
					requiredPath(environment, "PINPOP_EVALUATION_REPORT_DIRECTORY"),
					path(environment, "PINPOP_EVALUATION_PREDECESSOR_RECORD"),
					path(environment, "PINPOP_EVALUATION_RESEARCH_BASELINE"),
					path(environment, "PINPOP_EVALUATION_RESEARCH_PRODUCER_RECORD"),
					path(environment, "PINPOP_EVALUATION_REVIEW_DIRECTORY"),
					path(environment, "PINPOP_EVALUATION_PILOT_REPORT"),
					path(environment, "PINPOP_EVALUATION_PILOT_CORPUS"),
					path(environment, "PINPOP_EVALUATION_PILOT_CLEANUP_RECEIPT"), environment);
			approved = approver.apply(inputs);
			PreparedSession session = prepare.apply(approved);
			executionStarted = true;
			result = session.execute();
			session.finish(result);
			if (result.status() == EvaluationRunner.RunStatus.COMPLETE) {
				System.out.println("evaluation complete; sanitized reports written");
				return 0;
			}
			System.err.println("evaluation stopped; inspect the sanitized report");
			return 2;
		}
		catch (RuntimeException failure) {
			if (executionStarted) {
				boolean written = outside(repository, reportDirectory)
						&& EvaluationReport.writeFailure(approved, result);
				System.err.println("evaluation failed after execution started; "
						+ EvaluationReport.failureSummary(approved, result)
						+ "; failure receipt " + (written ? "written" : "not written"));
				return 4;
			}
			boolean rejected = failure instanceof EvaluationExecutionGate.GateFailure
					|| failure instanceof EvaluationRunProtocol.ProtocolFailure;
			String reason = rejected ? safe(failure.getMessage()) : "runner preflight failure";
			if (outside(repository, reportDirectory)) {
				EvaluationReport.writeRejection(reportDirectory, reason);
			}
			System.err.println("evaluation refused before provider calls: " + reason);
			return rejected ? 3 : 4;
		}
	}

	private static PreparedSession prepare(EvaluationExecutionGate.ApprovedRun approved) {
		EvaluationEvidenceReviewBundle rawBundle = EvaluationEvidenceReviewBundle.create(approved);
		EvaluationRunner.EvidenceReviewBundle sink = rawBundle == null
				? EvaluationRunner.EvidenceReviewBundle.none() : rawBundle;
		EvaluationRunner.Gateway gateway = new EvaluationLiveGateway(approved, sink);
		return new PreparedSession() {
			@Override public EvaluationRunner.RunResult execute() {
				return EvaluationRunner.production().run(approved, gateway, sink);
			}
			@Override public void finish(EvaluationRunner.RunResult result) {
				EvaluationReport.write(approved, result, rawBundle == null ? null : rawBundle.finish());
			}
		};
	}

	interface PreparedSession {
		EvaluationRunner.RunResult execute();
		void finish(EvaluationRunner.RunResult result);
	}

	private static boolean outside(Path repository, Path value) {
		try {
			return value != null && EvaluationExecutionGate.pathIsOutside(repository, value,
					"report directory");
		}
		catch (RuntimeException failure) { return false; }
	}

	private static Path requiredPath(Map<String, String> environment, String key) {
		Path value = path(environment, key);
		if (value == null) throw new EvaluationExecutionGate.GateFailure(key + " is required");
		return value;
	}

	private static Path path(Map<String, String> environment, String key) {
		String value = environment.get(key);
		if (value == null || value.isBlank()) return null;
		try { return Path.of(value); }
		catch (RuntimeException failure) {
			throw new EvaluationExecutionGate.GateFailure(key + " is invalid");
		}
	}

	private static String safe(String value) {
		return value != null && value.matches("[A-Za-z0-9 _.-]{1,160}")
				? value : "approval contract rejected";
	}
}
