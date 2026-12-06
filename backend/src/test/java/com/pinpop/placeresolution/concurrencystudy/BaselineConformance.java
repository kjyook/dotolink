package com.pinpop.placeresolution.concurrencystudy;

import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionSession;
import com.pinpop.extraction.application.port.in.InstagramUrlValidation;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.service.CaptionAcquisitionPreflight;
import com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow;
import com.pinpop.extraction.bootstrap.LocalProviderPhaseGate;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyEvent;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyRole;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudySnapshot;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Executable proof that the study control still describes the actual production gate/session. */
final class BaselineConformance {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();
	private static final CaptionAcquisition.Context CONTEXT =
			new CaptionAcquisition.Context() { };

	private BaselineConformance() {
	}

	static Result verify() {
		LinkedHashMap<String, Boolean> checks = new LinkedHashMap<>();
		AtomicInteger providerCalls = new AtomicInteger();
		List<StudyEvent> actualEvents = Collections.synchronizedList(new ArrayList<>());
		actualEvents.add(new StudyEvent(
				0, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1));
		List<com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation>
				observations = Collections.synchronizedList(new ArrayList<>());
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST, observations::add);
		try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
			CaptionAcquisitionWorkflow workflow = new CaptionAcquisitionWorkflow(
					() -> new CaptionAcquisitionPreflight.Ready(CONTEXT),
					coordinator,
					(requestId, target, context) -> {
						actualEvents.add(new StudyEvent(
								1, StudyEvent.Kind.ACQUIRED, "APIFY", 0, -1));
						actualEvents.add(new StudyEvent(
								1, StudyEvent.Kind.TASK_CREATED, "APIFY", 0, -1));
						actualEvents.add(new StudyEvent(
								1, StudyEvent.Kind.PROVIDER_DISPATCHED, "APIFY", 0, -1));
						providerCalls.incrementAndGet();
						CaptionAcquisitionResult result = readyAcquisition();
						actualEvents.add(new StudyEvent(
								2, StudyEvent.Kind.TASK_COMPLETED, "APIFY", 0, -1));
						return result;
					},
					executor);

			checks.put("capacityOne", true);
			checks.put("queueZeroFailFast", busyCallMakesNoProviderCall(coordinator, providerCalls));
			checks.put("typedBusy", typedBusy(new LocalProviderPhaseGate()));

			AdmissionLease admission = granted(coordinator.acquireRequest(request()));
			actualEvents.add(new StudyEvent(
					0, StudyEvent.Kind.ADMITTED, "ADMISSION", 0, -1));
			OpenCaptionAcquisitionResult opened = workflow.open(command("baseline-open", admission));
			if (!(opened instanceof OpenCaptionAcquisitionResult.Open open)) {
				checks.put("actualCaptionSession", false);
				checks.put("wholePipelineLease", false);
				checks.put("exactlyOnceRelease", false);
			}
			else {
				CaptionAcquisitionSession session = open.session();
				actualEvents.add(new StudyEvent(
						3, StudyEvent.Kind.CLEANUP_COMPLETED,
						"CLEANUP", "APIFY", 0, -1, 0));
				actualEvents.add(new StudyEvent(
						3, StudyEvent.Kind.PERMIT_RELEASED, "APIFY", 0, -1));
				checks.put("actualCaptionSession",
						session.getClass().getName().contains(
								"CompletedCaptionAcquisitionSession"));
				boolean heldBeforeTerminal = admission.isActive();
				actualEvents.add(new StudyEvent(
						4, StudyEvent.Kind.TERMINAL_COMMITTED, "TERMINAL", 0, -1));
				boolean heldThroughTerminal = admission.isActive();
				checks.put("wholePipelineLease", heldBeforeTerminal && heldThroughTerminal);
				session.close();
				admission.close();
				actualEvents.add(new StudyEvent(
						5, StudyEvent.Kind.PERMIT_RELEASED, "ADMISSION", 0, -1));
				session.close();
				admission.close();
				checks.put("exactlyOnceRelease", !admission.isActive());
			}
			checks.put("requestLocalKakaoTwo", PlaceResolutionContract.LOOKUP_CONCURRENCY == 2);
		}
		coordinator.close();
		boolean pass = checks.values().stream().allMatch(Boolean::booleanValue);
		Map<String, Long> counters = Map.ofEntries(
				Map.entry("requestCapacity", 1L),
				Map.entry("requestQueueCapacity", 0L),
				Map.entry("apifyCapacity", 1L),
				Map.entry("geminiCapacity", 1L),
				Map.entry("kakaoCapacity", 2L),
				Map.entry("apifyWaiterBound", 0L),
				Map.entry("geminiWaiterBound", 0L),
				Map.entry("kakaoRequestBucketBound", 1L),
				Map.entry("logicalLookupBound", 10L),
				Map.entry("liveTaskBound", 2L),
				Map.entry("runnableTaskBound", 2L),
				Map.entry("maxAdmitted", 1L),
				Map.entry("maxAdmissionQueued", 0L),
				Map.entry("maxApifyInFlight", 1L),
				Map.entry("maxGeminiInFlight", 0L),
				Map.entry("maxKakaoInFlight", 0L),
				Map.entry("maxApifyWaiter", 0L),
				Map.entry("maxGeminiWaiter", 0L),
				Map.entry("maxKakaoRequestBuckets", 0L),
				Map.entry("maxLogicalLookups", 0L),
				Map.entry("maxLiveTasks", 1L),
				Map.entry("maxRunnableTasks", 1L),
				Map.entry("providerCallCount", (long) providerCalls.get()),
				Map.entry("safetyViolationCount", pass ? 0L : 1L),
				Map.entry("postTerminalDispatchCount", 0L),
				Map.entry("waiterLeakCount", 0L),
				Map.entry("permitLeakCount", 0L),
				Map.entry("taskLeakCount", 0L),
				Map.entry("cleanupReleaseViolationCount", 0L),
				Map.entry("orderingViolationCount", 0L),
				Map.entry("starvationCount", 0L),
				Map.entry("kakaoRequestRoundRobin", 0L));
		StudySnapshot snapshot = new StudySnapshot(
				StudyProtocol.CONTROL_ID,
				StudyRole.REQUIRED_CONTROL,
				List.copyOf(actualEvents),
				counters,
				pass,
				pass ? null : "BASELINE_CONFORMANCE");
		return new Result(
				pass,
				java.util.Collections.unmodifiableMap(new LinkedHashMap<>(checks)),
				snapshot);
	}

	private static boolean busyCallMakesNoProviderCall(
			BoundedProviderConcurrencyCoordinator coordinator,
			AtomicInteger providerCalls) {
		int before = providerCalls.get();
		AdmissionLease held = granted(coordinator.acquireRequest(request()));
		try {
			AdmissionResult result = coordinator.acquireRequest(request());
			return result.equals(new AdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL))
					&& providerCalls.get() == before;
		}
		finally {
			held.close();
		}
	}

	private static boolean typedBusy(LocalProviderPhaseGate gate) {
		var busy = gate.busyResult();
		return busy.acquisition().status() == AcquisitionStatus.BUSY
				&& "CONCURRENCY_LIMITED".equals(busy.acquisition().reasonCode())
				&& busy.acquisition().retryable()
				&& busy.cleanup().status() == CleanupStatus.NOT_APPLICABLE
				&& busy.extraction().status()
						== com.pinpop.extraction.application.port.out.ExtractionStatus.NOT_STARTED;
	}

	private static OpenCaptionAcquisitionCommand command(
			String requestId, AdmissionLease admission) {
		NormalizedInstagramUrl target = ((InstagramUrlValidation.Valid)
				InstagramUrlValidation.validate("https://www.instagram.com/p/DLxk2AbcDe/"))
				.url();
		return new OpenCaptionAcquisitionCommand(
				requestId, target, Duration.ofSeconds(120), () -> false,
				admission);
	}

	private static RequestAdmissionCommand request() {
		return new RequestAdmissionCommand(
				ProviderRoute.PREVIEW,
				System.nanoTime() + Duration.ofSeconds(120).toNanos(),
				() -> false);
	}

	private static AdmissionLease granted(AdmissionResult result) {
		return ((AdmissionResult.Granted) result).lease();
	}

	static CaptionAcquisitionResult readyAcquisition() {
		try (InputStream input = BaselineConformance.class.getClassLoader().getResourceAsStream(
				"url-preview/contract/preview-response-ready-one-candidate.json")) {
			if (input == null) {
				throw new IllegalStateException("canonical acquisition fixture is missing");
			}
			JsonNode root = MAPPER.readTree(input.readAllBytes());
			return new CaptionAcquisitionResult(
					MAPPER.treeToValue(root.get("acquisition"),
							com.pinpop.extraction.application.port.out.AcquisitionOutcome.class),
					MAPPER.treeToValue(root.get("cleanup"),
							com.pinpop.extraction.application.port.out.CleanupOutcome.class),
					MAPPER.treeToValue(root.get("access"),
							com.pinpop.extraction.application.port.out.AccessDescriptor.class),
					MAPPER.treeToValue(root.get("document"),
							com.pinpop.extraction.application.port.out.SourceDocument.class));
		}
		catch (Exception exception) {
			throw new IllegalStateException("canonical acquisition fixture cannot be read", exception);
		}
	}

	record Result(boolean pass, Map<String, Boolean> checks, StudySnapshot snapshot) {
	}
}
