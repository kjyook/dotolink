package com.pinpop.placeresolution.concurrencystudy;

import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.placeresolution.concurrencystudy.adapter.StudyEvent;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudySnapshot;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Actual runner, production-witness and focused-contract transition evidence. */
final class ProductionTransitionConformance {

	static final String VERSION =
			"pinpop.place-resolution-provider-concurrency-transition-evidence/v3";
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String BEFORE_ID = "current-global-fail-fast-n1-q0";
	private static final String AFTER_ID = "provider-n8-q8-a2-g2-k4-call-fifo";
	private static final String BEFORE_CONFIGURATION =
			"CURRENT_GLOBAL_FAIL_FAST,1,0,1,1,1,CALL_FIFO";
	private static final String AFTER_CONFIGURATION =
			"PROVIDER_SCOPED,8,8,2,2,4,CALL_FIFO";
	private static final List<FocusedMethod> FOCUSED_METHODS = List.of(
			focused("com.pinpop.providerconcurrency.BoundedProviderConcurrencyCoordinatorTest",
					"providerScopedAdmissionIsN8Q8FifoAndNeverBarges"),
			focused("com.pinpop.providerconcurrency.BoundedProviderConcurrencyCoordinatorTest",
					"rollbackModeIsTheExactN1Q0FailFastControl"),
			focused("com.pinpop.providerconcurrency.BoundedProviderConcurrencyCoordinatorTest",
					"providerCapsAndStageOrderAreFailClosedWithoutHoldAndWait"),
			focused("com.pinpop.providerconcurrency.BoundedProviderConcurrencyCoordinatorTest",
					"cancelledGeminiWaiterIsRemovedWithCallZeroBeforeTheNextGrant"),
			focused("com.pinpop.providerconcurrency.BoundedProviderConcurrencyCoordinatorTest",
					"geminiDeadlineAndInterruptRemoveTheExactWaiterWithoutACall"),
			focused("com.pinpop.providerconcurrency.BoundedProviderConcurrencyCoordinatorTest",
					"exactDeadlineCancellationDoubleCloseAndShutdownAllRemainTerminal"),
			focused("com.pinpop.providerconcurrency.BoundedProviderConcurrencyCoordinatorTest",
					"apifyCleanupMustBeRecordedExactlyOnceBeforePermitRelease"),
			focused("com.pinpop.providerconcurrency.BoundedProviderConcurrencyCoordinatorTest",
					"shutdownInterruptsAnActiveProviderOwnerAndWaitsForCleanupAndRequestDrain"),
			focused("com.pinpop.providerconcurrency.KakaoLookupDispatcherTest",
					"exactFourWorkersBoundCallsAndRequestLocalLogicalLanesToTwo"),
			focused("com.pinpop.providerconcurrency.KakaoLookupDispatcherTest",
					"queuedCancellationRemovesTheIntentBeforeDispatchAndLeavesNoLogicalResidual"),
			focused("com.pinpop.providerconcurrency.KakaoLookupDispatcherTest",
					"runningCancellationWaitsForNaturalTransportTerminalBeforeReleasingTheLane"),
			focused("com.pinpop.providerconcurrency.KakaoLookupDispatcherTest",
					"shutdownRemovesEveryDrainedRequestBucketEvenWithoutCallerCompletion"),
			focused("com.pinpop.providerconcurrency.ProviderConcurrencyLoopbackFixtureTest",
					"requestBApifyOverlapsRequestAGeminiAndKakaoWithoutHoldingTwoStages"));

	private ProductionTransitionConformance() {
	}

	static Evidence verify(Path repositoryRoot) {
		List<RunnerResult> runners = List.of(
				runner(ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST),
				runner(ProviderConcurrencyMode.PROVIDER_SCOPED));
		List<WitnessResult> witnesses = List.of(
				rollbackAdmissionWitness(), admissionWitness(), apifyWitness(), kakaoWitness());
		FocusedTestEvidence focusedTests = focusedTests(repositoryRoot);
		int runnerViolations = (int) runners.stream().filter(value -> !value.passed()).count();
		int witnessViolations = (int) witnesses.stream().filter(value -> !value.passed()).count();
		RunnerEvidence runnerEvidence = new RunnerEvidence(
				2, 2 - runnerViolations, digestRunners(runners), runnerViolations);
		WitnessEvidence witnessEvidence = new WitnessEvidence(
				3, 4, 4 - witnessViolations, digestWitnesses(witnesses), witnessViolations);
		int violations = runnerEvidence.violationCount()
				+ witnessEvidence.violationCount() + focusedTests.violationCount();
		return new Evidence(
				ProductionProviderConcurrencyEvidence.classSetDigest(),
				runnerEvidence, witnessEvidence, focusedTests, violations);
	}

	private static RunnerResult runner(ProviderConcurrencyMode mode) {
		String subject = mode == ProviderConcurrencyMode.PROVIDER_SCOPED ? AFTER_ID : BEFORE_ID;
		String configuration = mode == ProviderConcurrencyMode.PROVIDER_SCOPED
				? AFTER_CONFIGURATION : BEFORE_CONFIGURATION;
		try {
			StudySnapshot snapshot = ProviderConcurrencyProtocolAdapterTest
					.verifyForEvidence(mode).getFirst();
			boolean capacity = mode == ProviderConcurrencyMode.PROVIDER_SCOPED
					? snapshot.counters().getOrDefault("requestCapacity", -1L) == 8L
							&& snapshot.counters().getOrDefault("kakaoCapacity", -1L) == 4L
					: snapshot.counters().getOrDefault("requestCapacity", -1L) == 1L
							&& snapshot.counters().getOrDefault("requestQueueCapacity", -1L) == 0L
							&& snapshot.counters().getOrDefault("kakaoCapacity", -1L) == 2L;
			return new RunnerResult(
					subject, sha256Line(configuration), eventDigest(snapshot),
					counterDigest(snapshot), snapshot.safetyPass() && capacity);
		}
		catch (RuntimeException exception) {
			return new RunnerResult(
					subject, sha256Line(configuration), sha256Line("FAILED"),
					sha256Line(exception.getClass().getSimpleName()), false);
		}
	}

	private static WitnessResult rollbackAdmissionWitness() {
		List<com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation>
				observations = new ArrayList<>();
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST, observations::add);
		AdmissionLease active = null;
		boolean passed = false;
		try {
			long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
			AdmissionResult first = coordinator.acquireRequest(new RequestAdmissionCommand(
					ProviderRoute.PLACE_RESOLUTION, deadline, () -> false));
			active = ((AdmissionResult.Granted) first).lease();
			AdmissionResult second = coordinator.acquireRequest(new RequestAdmissionCommand(
					ProviderRoute.PLACE_RESOLUTION, deadline, () -> false));
			passed = second.equals(new AdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL))
					&& observations.stream().noneMatch(value -> value.metricName().equals(
							"pinpop.provider.concurrency.request.calls"));
		}
		finally {
			if (active != null) {
				active.close();
			}
			coordinator.close();
		}
		return witness(
				"admission-bounds-fifo-full", BEFORE_ID, BEFORE_CONFIGURATION,
				observations.stream()
						.map(ProductionTransitionConformance::observation).toList(),
				Map.of("requestCapacity", 1L, "requestQueueCapacity", 0L,
						"admitted", 1L, "rejected", 1L),
				Map.of("successOrPartial", 1L, "rejected", 1L), List.of(),
				Map.of("waiters", 0L, "permits", 0L, "tasks", 0L, "logical", 0L), passed);
	}

	private static WitnessResult admissionWitness() {
		try {
			StudySnapshot snapshot = ProviderConcurrencyProtocolAdapterTest
					.executeProductionAdmissionQueuePath();
			boolean passed = snapshot.safetyPass()
					&& snapshot.counters().getOrDefault("maxAdmitted", -1L) == 8L
					&& snapshot.counters().getOrDefault("maxAdmissionQueued", -1L) == 8L
					&& count(snapshot, StudyEvent.Kind.REJECTED, "ADMISSION") == 1L;
			return witness(
					"admission-bounds-fifo-full", AFTER_ID, AFTER_CONFIGURATION,
					events(snapshot), snapshot.counters(),
					Map.of("successOrPartial", 16L, "rejected", 1L),
					providerCalls(snapshot), residuals(snapshot), passed);
		}
		catch (RuntimeException exception) {
			return failedWitness(
					"admission-bounds-fifo-full", AFTER_ID, AFTER_CONFIGURATION, exception);
		}
	}

	private static WitnessResult apifyWitness() {
		try {
			StudySnapshot snapshot = ProviderConcurrencyProtocolAdapterTest
					.executeProductionRepresentativeApifyPath();
			boolean passed = snapshot.safetyPass()
					&& snapshot.counters().getOrDefault("maxApifyInFlight", -1L) == 2L
					&& snapshot.counters().getOrDefault("maxApifyWaiter", -1L) == 1L
					&& count(snapshot, StudyEvent.Kind.QUEUED, "APIFY") == 1L
					&& count(snapshot, StudyEvent.Kind.WAITER_GRANTED, "APIFY") == 1L
					&& count(snapshot, StudyEvent.Kind.PROVIDER_DISPATCHED, "APIFY") == 3L
					&& count(snapshot, StudyEvent.Kind.TASK_COMPLETED, "APIFY") == 3L
					&& count(snapshot, StudyEvent.Kind.CLEANUP_COMPLETED, "CLEANUP") == 3L
					&& count(snapshot, StudyEvent.Kind.WAITER_REMOVED, "APIFY") == 0L
					&& residuals(snapshot).values().stream().allMatch(value -> value == 0L);
			return witness(
					"apify-wait-cancel-deadline-cleanup", AFTER_ID, AFTER_CONFIGURATION,
					events(snapshot), snapshot.counters(),
					Map.of("successOrPartial", 3L),
					providerCalls(snapshot), residuals(snapshot), passed);
		}
		catch (RuntimeException exception) {
			return failedWitness(
					"apify-wait-cancel-deadline-cleanup", AFTER_ID, AFTER_CONFIGURATION,
					exception);
		}
	}

	private static WitnessResult kakaoWitness() {
		try {
			StudySnapshot snapshot = ProviderConcurrencyProtocolAdapterTest
					.executeProductionKakaoPath();
			boolean passed = snapshot.safetyPass()
					&& snapshot.counters().getOrDefault("maxKakaoInFlight", -1L) == 4L
					&& snapshot.counters().getOrDefault("maxLogicalLookups", -1L) == 4L
					&& snapshot.counters().getOrDefault("maxKakaoRequestBuckets", -1L) == 2L
					&& residuals(snapshot).values().stream().allMatch(value -> value == 0L);
			return witness(
					"kakao-global4-local2-drain", AFTER_ID, AFTER_CONFIGURATION,
					events(snapshot), snapshot.counters(),
					Map.of("successOrPartial", 2L), providerCalls(snapshot),
					residuals(snapshot), passed);
		}
		catch (RuntimeException exception) {
			return failedWitness(
					"kakao-global4-local2-drain", AFTER_ID, AFTER_CONFIGURATION, exception);
		}
	}

	private static FocusedTestEvidence focusedTests(Path repositoryRoot) {
		int passed = 0;
		for (FocusedMethod focused : FOCUSED_METHODS) {
			try {
				Class<?> type = Class.forName(focused.className());
				var constructor = type.getDeclaredConstructor();
				constructor.setAccessible(true);
				Object instance = constructor.newInstance();
				var method = type.getDeclaredMethod(focused.methodName());
				method.setAccessible(true);
				method.invoke(instance);
				passed++;
			}
			catch (ReflectiveOperationException exception) {
				Throwable cause = exception instanceof InvocationTargetException invocation
						? invocation.getCause() : exception;
				if (cause instanceof Error error) {
					throw error;
				}
			}
		}
		return new FocusedTestEvidence(
				FOCUSED_METHODS.size(), passed, focusedContractDigest(repositoryRoot),
				FOCUSED_METHODS.size() - passed);
	}

	private static String focusedContractDigest(Path repositoryRoot) {
		Map<String, String> sourceDigests = new LinkedHashMap<>();
		for (FocusedMethod method : FOCUSED_METHODS) {
			sourceDigests.computeIfAbsent(method.className(), className -> {
				Path source = repositoryRoot.resolve("backend/src/test/java/")
						.resolve(className.replace('.', '/') + ".java");
				try {
					return sha256(Files.readAllBytes(source));
				}
				catch (java.io.IOException exception) {
					throw new IllegalStateException("focused transition source is unreadable", exception);
				}
			});
		}
		ArrayNode values = MAPPER.createArrayNode();
		for (FocusedMethod method : FOCUSED_METHODS) {
			ObjectNode value = values.addObject();
			value.put("method", method.className() + '#' + method.methodName());
			value.put("sourceDigest", sourceDigests.get(method.className()));
		}
		return canonicalDigest(values);
	}

	private static WitnessResult witness(
			String witnessId,
			String subjectId,
			String configuration,
			List<String> events,
			Map<String, Long> counters,
			Map<String, Long> terminalPartition,
			List<String> providerCalls,
			Map<String, Long> residuals,
			boolean passed) {
		return new WitnessResult(
				witnessId, subjectId, sha256Line(configuration), digestLines(events),
				digestMap(counters), digestMap(terminalPartition), digestLines(providerCalls),
				digestMap(residuals), passed);
	}

	private static WitnessResult failedWitness(
			String witnessId, String subjectId, String configuration, RuntimeException exception) {
		String failed = exception.getClass().getSimpleName();
		return new WitnessResult(
				witnessId, subjectId, sha256Line(configuration), sha256Line(failed),
				sha256Line(failed), sha256Line(failed), sha256Line(failed),
				sha256Line(failed), false);
	}

	private static String digestRunners(List<RunnerResult> results) {
		ArrayNode values = MAPPER.createArrayNode();
		for (RunnerResult result : results) {
			ObjectNode value = values.addObject();
			value.put("subjectId", result.subjectId());
			value.put("configurationDigest", result.configurationDigest());
			value.put("eventDigest", result.eventDigest());
			value.put("derivedCounterDigest", result.derivedCounterDigest());
			value.put("passed", result.passed());
		}
		return canonicalDigest(values);
	}

	private static String digestWitnesses(List<WitnessResult> results) {
		ArrayNode values = MAPPER.createArrayNode();
		for (WitnessResult result : results) {
			ObjectNode value = values.addObject();
			value.put("witnessId", result.witnessId());
			value.put("subjectId", result.subjectId());
			value.put("configurationDigest", result.configurationDigest());
			value.put("eventDigest", result.eventDigest());
			value.put("derivedCounterDigest", result.derivedCounterDigest());
			value.put("terminalPartitionDigest", result.terminalPartitionDigest());
			value.put("providerCallDigest", result.providerCallDigest());
			value.put("residualDigest", result.residualDigest());
			value.put("passed", result.passed());
		}
		return canonicalDigest(values);
	}

	private static List<String> events(StudySnapshot snapshot) {
		return snapshot.events().stream().map(ProductionTransitionConformance::event)
				.sorted().toList();
	}

	private static List<String> providerCalls(StudySnapshot snapshot) {
		return snapshot.events().stream()
				.filter(value -> value.kind() == StudyEvent.Kind.PROVIDER_DISPATCHED)
				.map(ProductionTransitionConformance::event).sorted().toList();
	}

	private static Map<String, Long> residuals(StudySnapshot snapshot) {
		Map<String, Long> values = new LinkedHashMap<>();
		for (String key : List.of(
				"waiterLeakCount", "permitLeakCount", "taskLeakCount",
				"postTerminalDispatchCount", "postShutdownDispatcherWorkerResidual")) {
			values.put(key, snapshot.counters().getOrDefault(key, 0L));
		}
		return Map.copyOf(values);
	}

	private static long count(StudySnapshot snapshot, StudyEvent.Kind kind, String stage) {
		return snapshot.events().stream()
				.filter(value -> value.kind() == kind && stage.equals(value.stage())).count();
	}

	private static String eventDigest(StudySnapshot snapshot) {
		return digestLines(events(snapshot));
	}

	private static String counterDigest(StudySnapshot snapshot) {
		return digestMap(snapshot.counters());
	}

	private static String event(StudyEvent value) {
		return value.logicalTimeMillis() + "|" + value.kind() + "|" + value.stage() + "|"
				+ value.resource() + "|" + value.requestOrdinal() + "|"
				+ value.providerCallOrdinal();
	}

	private static String observation(
			com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation
					value) {
		return value.metricName() + '|' + value.route() + '|' + value.stage() + '|'
				+ value.outcome() + '|' + value.reason() + '|' + value.state() + '|'
				+ value.value();
	}

	private static String digestMap(Map<String, Long> values) {
		return digestLines(values.entrySet().stream().sorted(Map.Entry.comparingByKey())
				.map(entry -> entry.getKey() + '=' + entry.getValue()).toList());
	}

	private static String digestLines(List<String> values) {
		return sha256((String.join("\n", values) + "\n").getBytes(StandardCharsets.UTF_8));
	}

	private static String sha256Line(String value) {
		return sha256((value + "\n").getBytes(StandardCharsets.UTF_8));
	}

	private static String canonicalDigest(ArrayNode values) {
		byte[] bytes = MAPPER.writeValueAsBytes(values);
		byte[] canonical = java.util.Arrays.copyOf(bytes, bytes.length + 1);
		canonical[canonical.length - 1] = '\n';
		return sha256(canonical);
	}

	private static String sha256(byte[] value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
		}
		catch (java.security.NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private static FocusedMethod focused(String className, String methodName) {
		return new FocusedMethod(className, methodName);
	}

	record Evidence(
			String productionClassSetDigest,
			RunnerEvidence runners,
			WitnessEvidence witnesses,
			FocusedTestEvidence focusedTests,
			int violationCount) {
	}

	record RunnerEvidence(int requiredCount, int passedCount, String digest, int violationCount) {
	}

	record WitnessEvidence(
			int requiredWitnessCount,
			int executedSubjectWitnessCount,
			int passedSubjectWitnessCount,
			String digest,
			int violationCount) {
	}

	record FocusedTestEvidence(
			int requiredCount, int passedCount, String contractDigest, int violationCount) {
	}

	private record RunnerResult(
			String subjectId,
			String configurationDigest,
			String eventDigest,
			String derivedCounterDigest,
			boolean passed) {
	}

	private record WitnessResult(
			String witnessId,
			String subjectId,
			String configurationDigest,
			String eventDigest,
			String derivedCounterDigest,
			String terminalPartitionDigest,
			String providerCallDigest,
			String residualDigest,
			boolean passed) {
	}

	private record FocusedMethod(String className, String methodName) {
	}
}
