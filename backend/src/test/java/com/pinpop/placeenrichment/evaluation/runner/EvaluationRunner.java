package com.pinpop.placeenrichment.evaluation.runner;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.LongSupplier;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.KakaoMapEvidence;
import com.pinpop.placeenrichment.evaluation.core.MapFirstEnrichmentContract;
import com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract;
import com.pinpop.placeenrichment.evaluation.core.Search10QualityContract;
import com.pinpop.placeenrichment.evaluation.core.Search10SelectionFallback;

/** Search10 -> name/branch selection -> Select3 -> Extract/fallback -> Flash -> quality. */
final class EvaluationRunner {

	private final RuntimeTime time;
	private final Search10EvaluationContract.Planner planner = new Planner();
	private final Search10ExtractContract.Coordinator coordinator =
			new Search10ExtractContract.Coordinator();
	private final EvaluationCandidateAdapter candidateAdapter = EvaluationCandidateAdapter.search10();
	private final Search10CandidatePolicy candidatePolicy = new Search10CandidatePolicy();
	private final Search10SelectionFallback selectionFallback = new Search10SelectionFallback();
	private final Search10QualityContract.QualityGate qualityGate =
			new Search10QualityContract.QualityGate();

	EvaluationRunner(RuntimeTime time) { this.time = Objects.requireNonNull(time); }

	static EvaluationRunner production() {
		return new EvaluationRunner(new SystemRuntimeTime());
	}

	RunResult run(EvaluationExecutionGate.ApprovedRun approved, Gateway gateway,
			EvidenceReviewBundle reviewBundle) {
		Objects.requireNonNull(approved);
		Objects.requireNonNull(gateway);
		Objects.requireNonNull(reviewBundle);
		Instant startedAt = this.time.now();
		long startedNanos = this.time.nanoTime();
		DispatchControl control = new DispatchControl(approved.record().authority(),
				startedAt, this.time);
		List<CaseRun> cases = new ArrayList<>();
		RunStatus status = RunStatus.COMPLETE;
		String stopReason = null;
		Stage stopStage = null;
		String stopTerminal = null;
		String stoppedCaseId = null;
		long stoppedCaseElapsed = 0;
		String activeCaseId = null;
		try {
			for (EvaluationRunProtocol.CaseInput input : approved.corpus().cases()) {
				activeCaseId = input.reportCaseId();
				control.beginCase(input.reportCaseId());
				cases.add(runCase(approved, input, gateway, control, reviewBundle));
				activeCaseId = null;
			}
		}
		catch (DispatchStop stopped) {
			status = RunStatus.STOPPED;
			stopReason = stopped.reason();
			stopStage = stopped.stage();
			stopTerminal = stopped instanceof DeadlineExceeded
					|| stopped instanceof CaseStopped value && value.deadline()
					? "deadline_exceeded" : "dispatch_blocked";
			if (stopped instanceof CaseStopped value) {
				cases.add(value.caseRun());
				stoppedCaseId = value.caseRun().reportCaseId();
				stoppedCaseElapsed = value.caseRun().elapsedMillis();
			}
			else {
				stoppedCaseId = activeCaseId;
			}
		}
		catch (RuntimeException defect) {
			status = RunStatus.STOPPED;
			stopReason = "runner_failure";
		}
		finally {
			try { gateway.close(); }
			catch (RuntimeException failure) {
				status = RunStatus.STOPPED;
				stopReason = "resource_close_failure";
			}
		}
		return new RunResult(status, stopReason, stopStage, stopTerminal, stoppedCaseId,
				stoppedCaseElapsed, startedAt, this.time.now(),
				Duration.ofNanos(Math.max(0, this.time.nanoTime() - startedNanos)).toMillis(),
				control.callCount(), control.costSnapshot(), control.callRecords(), List.copyOf(cases));
	}

	private CaseRun runCase(EvaluationExecutionGate.ApprovedRun approved,
			EvaluationRunProtocol.CaseInput input, Gateway gateway, DispatchControl control,
			EvidenceReviewBundle reviewBundle) {
		if (approved.record().authority().mapFirst())
			return runMapFirstCase(input, gateway, control, reviewBundle);
		long caseStarted = this.time.nanoTime();
		Map<Stage, StageRecord> stages = new EnumMap<>(Stage.class);
		TargetProfile target = new TargetProfile(input.target(), input.branchName());
		PipelinePlan plan = null;
		CaseState state = null;
		Search10ExtractContract.AcquisitionBatch acquisitions = null;
		MechanicalValidation validation = null;
		Search10CandidatePolicy.Assessment assessment = null;
		Search10QualityContract.QualityDecision quality = null;
		ReviewMaterial reviewMaterial = ReviewMaterial.UPSTREAM_TERMINAL;
		try {

		SearchAcquisition search = localStage(Stage.SEARCH, stages, control,
				() -> gateway.search(target, control), acquisitionOutcome());
		plan = this.planner.plan(target, search);
		if (search.downstreamAllowed() && plan.sourceSelection().selected().isEmpty()) {
			DeferredStop selectionStop = new DeferredStop();
			int beforeSelection = control.callRecordCount();
			Search10SelectionFallback.Result recovery = this.selectionFallback.run(target,
					search.sources(), invocation -> {
						try { return gateway.selectSources(invocation, control); }
						catch (DispatchStop stop) { selectionStop.remember(stop); throw stop; }
					});
			plan = Search10SelectionFallback.apply(plan, recovery);
			stages.put(Stage.SELECTION_RECOVERY, externalStage(Stage.SELECTION_RECOVERY,
					control, beforeSelection, recovery.outcome()));
			selectionStop.mark(stages);
			selectionStop.rethrow();
		}
		state = plan.state();
		stages.put(Stage.TARGET_SELECTION, localRecord(Stage.TARGET_SELECTION,
				plan.targetSelection().outcome().code()));
		stages.put(Stage.SOURCE_SELECTION, localRecord(Stage.SOURCE_SELECTION,
				plan.sourceSelection().outcome().code()));
		if (plan.state().terminal() != CaseTerminal.RUNNING) {
			if (plan.state().terminal() == CaseTerminal.SAFE_STOP)
				reviewMaterial = reviewBundle.captureSearch(input, search, plan);
			fillNotRun(stages, Stage.BASIC_EXTRACT, Stage.ADVANCED_EXTRACT, Stage.FLASH,
					Stage.QUALITY);
			return caseRun(input, plan, plan.state(), null, null, null, null, reviewMaterial,
					stages, caseStarted, control);
		}

		DeferredStop deferred = new DeferredStop();
		int beforeExtract = control.callRecordCount();
		try {
			acquisitions = this.coordinator.acquire(target, plan.sourceSelection().selected(),
					control.deadline(), new CoordinatorTime(control),
					new Search10ExtractContract.ExtractTransport() {
						@Override public Search10ExtractContract.BasicBatch basic(List<URI> urls) {
							deferred.rethrow();
							try { return gateway.basicExtract(urls, control); }
							catch (DispatchStop stop) { deferred.remember(stop); throw stop; }
						}
						@Override public Search10ExtractContract.AdvancedReply advanced(URI url) {
							deferred.rethrow();
							try { return gateway.advancedExtract(url, control); }
							catch (DispatchStop stop) { deferred.remember(stop); throw stop; }
						}
					});
		}
		finally {
			stages.put(Stage.BASIC_EXTRACT, externalStage(Stage.BASIC_EXTRACT, control,
					beforeExtract));
			stages.put(Stage.ADVANCED_EXTRACT, externalStage(Stage.ADVANCED_EXTRACT, control,
					beforeExtract));
		}
		state = plan.state().withSourceAcquisitions(acquisitions.sourceStates());
		deferred.mark(stages);
		deferred.rethrow();
		if (state.terminal() != CaseTerminal.RUNNING) {
			fillNotRun(stages, Stage.FLASH, Stage.QUALITY);
			return caseRun(input, plan, state, acquisitions, null, null, null, reviewMaterial,
					stages, caseStarted, control);
		}

		Search10ExtractContract.FlashInput flashInput = acquisitions.flashInput(target);
		int beforeFlash = control.callRecordCount();
		DeferredStop flashStop = new DeferredStop();
		EvaluationCandidateAdapter.Search10Output output = this.candidateAdapter.runSearch10(
				Arm.C, input.target(), flashInput,
				invocation -> {
					try { return gateway.flash(invocation, control); }
					catch (DispatchStop stop) { flashStop.remember(stop); throw stop; }
				});
		Candidate rawCandidate = output.candidate();
		stages.put(Stage.FLASH, externalStage(Stage.FLASH, control, beforeFlash,
				candidateReason(rawCandidate.outcome())));
		flashStop.mark(stages);
		flashStop.rethrow();
		Set<String> targetEligibleIds = acquisitions.sources().stream()
				.filter(source -> Search10ExtractContract.effectiveBranchRelation(target, source)
						.targetFactEligible())
				.map(source -> source.source().document().sourceId())
				.collect(java.util.stream.Collectors.toSet());
		Map<String, String> explicitBranches = new java.util.LinkedHashMap<>();
		if (target.branchName() == null)
			for (Search10ExtractContract.SourceAcquisition source : acquisitions.sources()) {
				String branch = Search10ExtractContract.observedBranch(target, source);
				if (branch != null && Search10ExtractContract.effectiveBranchRelation(target, source)
						!= Search10EvaluationContract.BranchRelation.SAME_ADDRESS)
					explicitBranches.put(source.source().document().sourceId(), branch);
			}
		validation = Search10ExtractContract.validateCandidate(rawCandidate,
				acquisitions.usableEvidence(), targetEligibleIds, explicitBranches);
		assessment = this.candidatePolicy.assess(target, acquisitions, output, validation);
		validation = assessment.validation();
		quality = this.qualityGate.assess(target,
				acquisitions.sources(), validation, Set.of(), assessment.unresolved());
		stages.put(Stage.QUALITY, localRecord(Stage.QUALITY, quality.outcome().code()));
		state = state.withCandidate(quality.outcome());

		reviewMaterial = reviewBundle.capture(input, search, plan, acquisitions, validation,
				assessment);
		return caseRun(input, plan, state, acquisitions, validation, quality, assessment,
				reviewMaterial, stages, caseStarted, control);
		}
		catch (DispatchStop stopped) {
			fillNotRun(stages, Stage.values());
			CaseTerminal terminal = stopped instanceof DeadlineExceeded
					? CaseTerminal.DEADLINE_EXCEEDED : CaseTerminal.DISPATCH_BLOCKED;
			throw new CaseStopped(stopped, partialCaseRun(input, plan, terminal,
					stopped.reason(), acquisitions, validation, quality, assessment, reviewMaterial,
					stages, caseStarted, control));
		}
	}

	private CaseRun partialCaseRun(EvaluationRunProtocol.CaseInput input, PipelinePlan plan,
			CaseTerminal terminal, String terminalReason,
			Search10ExtractContract.AcquisitionBatch acquisitions,
			MechanicalValidation validation, Search10QualityContract.QualityDecision quality,
			Search10CandidatePolicy.Assessment assessment,
			ReviewMaterial reviewMaterial, Map<Stage, StageRecord> stages, long started,
			DispatchControl control) {
		List<ExcludedSource> targetExcluded = plan == null
				? List.of() : plan.targetSelection().excluded();
		List<ExcludedSource> selectionExcluded = plan == null
				? List.of() : plan.sourceSelection().excluded();
		int selected = plan == null ? 0 : plan.sourceSelection().selected().size();
		long elapsed = Duration.ofNanos(Math.max(0, this.time.nanoTime() - started)).toMillis();
		return new CaseRun(input.reportCaseId(), terminal, terminalReason,
				targetExcluded.size(), selected, selectionExcluded.size(),
				exclusionCounts(targetExcluded), exclusionCounts(selectionExcluded),
				input.branchName() != null, selectedRelations(input, plan, acquisitions), acquisitions,
				validation, quality, assessment, reviewMaterial, Map.copyOf(stages), elapsed,
				control.caseCost(input.reportCaseId()));
	}

	private CaseRun runMapFirstCase(EvaluationRunProtocol.CaseInput input, Gateway gateway,
			DispatchControl control, EvidenceReviewBundle reviewBundle) {
		long started = this.time.nanoTime();
		Map<Stage, StageRecord> stages = new EnumMap<>(Stage.class);
		TargetProfile target = new TargetProfile(input.target(), input.branchName());
		KakaoMapEvidence.Capture capture = new KakaoMapEvidence.Capture(KakaoMapEvidence.placeUrl(input.providerPlaceId()),
				"", SourceCoverage.UNKNOWN, KakaoMapEvidence.Outcome.EMPTY, List.of());
		MechanicalValidation map = new MechanicalValidation(EvaluationMapFirstSupport.empty(CandidateOutcome.NO_FACTS), List.of());
		MechanicalValidation validation = map;
		Search10CandidatePolicy.Assessment mapAssessment = null, assessment = null;
		Search10ExtractContract.AcquisitionBatch acquisitions = null;
		MapFirstEnrichmentContract.Merge merge = null;
		MapFirstEnrichmentContract.SearchDiagnostic diagnostic = null;
		Set<Field> missing = MapFirstEnrichmentContract.OBJECTIVE_FIELDS;
		SearchAcquisition search = null;
		PipelinePlan plan = null;
		boolean keywordOnly = false;
		List<Search10ExtractContract.SourceAcquisition> webViews = List.of();
		try {
			capture = localStage(Stage.MAP_EXTRACT, stages, control,
					() -> KakaoMapEvidence.capture(input.providerPlaceId(), gateway.mapExtract(input.providerPlaceId(), control)),
					value -> "map_" + value.outcome().name().toLowerCase(java.util.Locale.ROOT));
			if (capture.hardStop()) throw new DispatchBlocked(Stage.MAP_EXTRACT, "map_access_blocked");
			if (capture.usable()) {
				int before = control.callRecordCount();
				DeferredStop deferred = new DeferredStop();
				var output = EvaluationCandidateAdapter.mapFirst(MapFirstEnrichmentContract.mapContext(capture))
						.runSearch10(Arm.C, input.target(), capture.flashInput(), invocation -> {
							try { return gateway.mapFlash(invocation, control); }
							catch (DispatchStop stopped) { deferred.remember(stopped); throw stopped; }
						});
				stages.put(Stage.MAP_FLASH, externalStage(Stage.MAP_FLASH, control, before, candidateReason(output.candidate().outcome())));
				deferred.mark(stages); deferred.rethrow();
				mapAssessment = EvaluationMapFirstSupport.mapAssessment(target, capture, output);
				map = mapAssessment.validation(); validation = map;
				reviewBundle.trace(input.reportCaseId(), "MAP_VALIDATION", EvaluationMapFirstSupport.validationTrace(
						output.candidate(), map, EvaluationMapFirstSupport.mapViews(target, capture)));
				if (map.candidate().outcome() == CandidateOutcome.INPUT_LIMIT)
					return finishMapCase(input, plan, search, acquisitions, validation, mapAssessment, capture, map,
							missing, false, null, diagnostic, webViews, stages, started, control, reviewBundle,
							CaseTerminal.STRUCTURE_FAILED, "map_input_limit", true);
			}
			missing = MapFirstEnrichmentContract.missingFields(map.candidate());
			keywordOnly = missing.isEmpty();
			Set<Field> requested = missing;
			SearchExchange exchange = localStage(Stage.SEARCH, stages, control,
					() -> gateway.search(target, requested, control), value -> value.acquisition().outcome().code());
			search = exchange.acquisition(); diagnostic = exchange.diagnostic();
			plan = selectMapWeb(target, search, gateway, control, stages);
			stages.put(Stage.TARGET_SELECTION, localRecord(Stage.TARGET_SELECTION, plan.targetSelection().outcome().code()));
			stages.put(Stage.SOURCE_SELECTION, localRecord(Stage.SOURCE_SELECTION, plan.sourceSelection().outcome().code()));
			if (plan.state().terminal() != CaseTerminal.RUNNING)
				return finishMapCase(input, plan, search, null, validation, mapAssessment, capture, map, missing,
						keywordOnly, null, diagnostic, webViews, stages, started, control, reviewBundle,
						map.candidate().facts().isEmpty() ? plan.state().terminal() : CaseTerminal.INCOMPLETE,
						plan.state().terminalReason(), true);

			Search10ExtractContract.FlashInput webInput;
			if (keywordOnly) {
				webViews = EvaluationMapFirstSupport.snippetViews(plan.sourceSelection().selected());
				webInput = EvaluationMapFirstSupport.snippets(target, webViews);
			}
			else {
				acquisitions = acquireMapWeb(target, plan, gateway, control, stages);
				webViews = acquisitions.sources();
				CaseState acquired = plan.state().withSourceAcquisitions(acquisitions.sourceStates());
				if (acquired.terminal() != CaseTerminal.RUNNING)
					return finishMapCase(input, plan, search, acquisitions, validation, mapAssessment, capture, map,
							missing, false, null, diagnostic, webViews, stages, started, control, reviewBundle,
							map.candidate().facts().isEmpty() ? acquired.terminal() : CaseTerminal.INCOMPLETE,
							acquired.terminalReason(), true);
				webInput = acquisitions.flashInput(target);
			}
			int before = control.callRecordCount();
			DeferredStop deferred = new DeferredStop();
			var output = EvaluationCandidateAdapter.mapFirst(MapFirstEnrichmentContract.webContext(map.candidate(), capture))
					.runSearch10(Arm.C, input.target(), EvaluationMapFirstSupport.webInput(capture, webInput), invocation -> {
						try { return gateway.flash(invocation, control); }
						catch (DispatchStop stopped) { deferred.remember(stopped); throw stopped; }
					});
			stages.put(Stage.FLASH, externalStage(Stage.FLASH, control, before, candidateReason(output.candidate().outcome())));
			deferred.mark(stages); deferred.rethrow();
			List<Search10ExtractContract.SourceAcquisition> allViews = new ArrayList<>(EvaluationMapFirstSupport.mapViews(target, capture));
			allViews.addAll(webViews);
			MechanicalValidation web = EvaluationMapFirstSupport.validateWeb(target, capture, output.candidate(), allViews);
			var webAssessment = this.candidatePolicy.assess(target,
					acquisitions == null ? EvaluationMapFirstSupport.policyProjection(webViews) : acquisitions, output, web);
			reviewBundle.trace(input.reportCaseId(), "WEB_VALIDATION", EvaluationMapFirstSupport.validationTrace(
					output.candidate(), webAssessment.validation(), allViews));
			merge = MapFirstEnrichmentContract.merge(map.candidate(), webAssessment.validation().candidate(), output.keywordMerges());
			List<MechanicalRejection> rejections = new ArrayList<>(map.rejections());
			rejections.addAll(webAssessment.validation().rejections());
			validation = new MechanicalValidation(merge.projection(), rejections);
			assessment = EvaluationMapFirstSupport.combine(validation, mapAssessment, webAssessment);
			boolean failed = !Set.of(CandidateOutcome.SUCCESS, CandidateOutcome.NO_FACTS).contains(validation.candidate().outcome());
			return finishMapCase(input, plan, search, acquisitions, validation, assessment, capture, map, missing,
					keywordOnly, merge, diagnostic, webViews, stages, started, control, reviewBundle,
					output.candidate().outcome() == CandidateOutcome.INPUT_LIMIT ? CaseTerminal.STRUCTURE_FAILED : null,
					output.candidate().outcome() == CandidateOutcome.INPUT_LIMIT ? "web_input_limit" : null, failed);
		}
		catch (DispatchStop stopped) {
			if (diagnostic == null) diagnostic = gateway.lastSearchDiagnostic();
			fillNotRun(stages, Stage.values());
			StageRecord old = stages.get(stopped.stage());
			stages.put(stopped.stage(), new StageRecord(stopped.stage(), stopped instanceof DeadlineExceeded
					? "deadline_exceeded" : "dispatch_blocked", stopped.reason(), old.calls(), old.latencyMillis()));
			MapFlow flow = new MapFlow(capture, map, missing, keywordOnly, merge, diagnostic, webViews);
			traceFinal(reviewBundle, input.reportCaseId(), stopped instanceof DeadlineExceeded
					? CaseTerminal.DEADLINE_EXCEEDED : CaseTerminal.DISPATCH_BLOCKED, stopped.reason(), validation, stages);
			ReviewMaterial material = reviewBundle.captureMapFirst(input, search, plan, acquisitions, validation,
					assessment == null ? mapAssessment : assessment, flow);
			throw new CaseStopped(stopped, partialCaseRun(input, plan, stopped instanceof DeadlineExceeded
					? CaseTerminal.DEADLINE_EXCEEDED : CaseTerminal.DISPATCH_BLOCKED, stopped.reason(), acquisitions,
					validation, null, assessment == null ? mapAssessment : assessment, material, stages, started, control).withMapFlow(flow));
		}
	}

	private PipelinePlan selectMapWeb(TargetProfile target, SearchAcquisition search, Gateway gateway,
			DispatchControl control, Map<Stage, StageRecord> stages) {
		PipelinePlan plan = this.planner.plan(target, search);
		if (search.downstreamAllowed() && plan.sourceSelection().selected().isEmpty()) {
			int before = control.callRecordCount();
			DeferredStop deferred = new DeferredStop();
			var recovery = this.selectionFallback.run(target, search.sources(), invocation -> {
				try { return gateway.selectSources(invocation, control); }
				catch (DispatchStop stopped) { deferred.remember(stopped); throw stopped; }
			});
			plan = Search10SelectionFallback.apply(plan, recovery);
			stages.put(Stage.SELECTION_RECOVERY, externalStage(Stage.SELECTION_RECOVERY, control, before, recovery.outcome()));
			deferred.mark(stages); deferred.rethrow();
		}
		return plan;
	}

	private Search10ExtractContract.AcquisitionBatch acquireMapWeb(TargetProfile target, PipelinePlan plan,
			Gateway gateway, DispatchControl control, Map<Stage, StageRecord> stages) {
		int before = control.callRecordCount();
		DeferredStop deferred = new DeferredStop();
		Search10ExtractContract.AcquisitionBatch result;
		try {
			result = this.coordinator.acquire(target, plan.sourceSelection().selected(), control.deadline(),
					new CoordinatorTime(control), new Search10ExtractContract.ExtractTransport() {
						@Override public Search10ExtractContract.BasicBatch basic(List<URI> urls) {
							deferred.rethrow();
							try { return gateway.basicExtract(urls, control); }
							catch (DispatchStop stopped) { deferred.remember(stopped); throw stopped; }
						}
						@Override public Search10ExtractContract.AdvancedReply advanced(URI url) {
							deferred.rethrow();
							try { return gateway.advancedExtract(url, control); }
							catch (DispatchStop stopped) { deferred.remember(stopped); throw stopped; }
						}
					});
		}
		finally {
			stages.put(Stage.BASIC_EXTRACT, externalStage(Stage.BASIC_EXTRACT, control, before));
			stages.put(Stage.ADVANCED_EXTRACT, externalStage(Stage.ADVANCED_EXTRACT, control, before));
		}
		deferred.mark(stages); deferred.rethrow();
		return result;
	}

	private CaseRun finishMapCase(EvaluationRunProtocol.CaseInput input, PipelinePlan plan, SearchAcquisition search,
			Search10ExtractContract.AcquisitionBatch acquisitions, MechanicalValidation validation,
			Search10CandidatePolicy.Assessment assessment, KakaoMapEvidence.Capture capture, MechanicalValidation map,
			Set<Field> missing, boolean keywordOnly, MapFirstEnrichmentContract.Merge merge,
			MapFirstEnrichmentContract.SearchDiagnostic diagnostic, List<Search10ExtractContract.SourceAcquisition> webViews,
			Map<Stage, StageRecord> stages, long started, DispatchControl control, EvidenceReviewBundle bundle,
			CaseTerminal terminal, String reason, boolean failure) {
		TargetProfile target = new TargetProfile(input.target(), input.branchName());
		List<Search10ExtractContract.SourceAcquisition> allViews = new ArrayList<>(EvaluationMapFirstSupport.mapViews(target, capture));
		allViews.addAll(webViews);
		var quality = this.qualityGate.assess(target, allViews,
				validation, MapFirstEnrichmentContract.OBJECTIVE_FIELDS, assessment != null && assessment.unresolved());
		// Intermediate failures remain in stages/rejections; completeness is assessed on final facts.
		stages.put(Stage.QUALITY, localRecord(Stage.QUALITY, quality.outcome().code()));
		fillNotRun(stages, Stage.values());
		MapFlow flow = new MapFlow(capture, map, missing, keywordOnly, merge, diagnostic, webViews);
		if (terminal == null) terminal = switch (quality.outcome()) {
			case USABLE -> CaseTerminal.USABLE; case INCOMPLETE -> CaseTerminal.INCOMPLETE;
			case STRUCTURE_FAILED, NOT_RUN -> CaseTerminal.STRUCTURE_FAILED;
		};
		else if (terminal == CaseTerminal.INCOMPLETE && quality.outcome() == CandidateExtractionOutcome.USABLE) {
			terminal = CaseTerminal.USABLE;
			reason = quality.outcome().code();
		}
		String finalReason = reason == null ? quality.outcome().code() : reason;
		traceFinal(bundle, input.reportCaseId(), terminal, finalReason, validation, stages);
		ReviewMaterial material = bundle.captureMapFirst(input, search, plan, acquisitions, validation, assessment, flow);
		return partialCaseRun(input, plan, terminal, finalReason,
				acquisitions, validation, quality, assessment, material, stages, started, control).withMapFlow(flow);
	}

	private static void traceFinal(EvidenceReviewBundle bundle, String caseId, CaseTerminal terminal,
			String reason, MechanicalValidation validation, Map<Stage, StageRecord> stages) {
		bundle.trace(caseId, "FINAL", Map.of("kind", "FINAL_DECISION", "terminal", terminal.name(),
				"terminalReason", reason, "candidateOutcome", validation.candidate().outcome().name(),
				"stages", stages.values().stream().map(stage -> Map.of("stage", stage.stage().name(),
						"outcome", stage.terminal(), "reason", stage.reason() == null ? "" : stage.reason(),
						"calls", stage.calls(), "latencyMillis", stage.latencyMillis())).toList()));
	}

	private <T> T localStage(Stage stage, Map<Stage, StageRecord> stages,
			DispatchControl control, Callable<T> call, java.util.function.Function<T, String> reason) {
		long started = this.time.nanoTime();
		int before = control.callRecordCount();
		try {
			T value = call.call();
			stages.put(stage, externalStage(stage, control, before, reason.apply(value), started));
			return value;
		}
		catch (DispatchStop stopped) {
			stages.put(stage, externalStage(stage, control, before, stopped.reason(), started));
			throw stopped;
		}
		catch (Exception failure) {
			stages.put(stage, externalStage(stage, control, before, "runner_failure", started));
			throw new IllegalStateException(failure);
		}
	}

	private static java.util.function.Function<SearchAcquisition, String> acquisitionOutcome() {
		return value -> value.outcome().code();
	}

	private StageRecord externalStage(Stage stage, DispatchControl control, int before) {
		return externalStage(stage, control, before, null, this.time.nanoTime());
	}

	private StageRecord externalStage(Stage stage, DispatchControl control, int before,
			String fallbackReason) {
		return externalStage(stage, control, before, fallbackReason, this.time.nanoTime());
	}

	private StageRecord externalStage(Stage stage, DispatchControl control, int before,
			String fallbackReason, long started) {
		List<CallRecord> calls = control.callRecordsSince(before).stream()
				.filter(value -> value.stage() == stage).toList();
		long latency = calls.stream().mapToLong(CallRecord::latencyMillis).sum();
		if (calls.isEmpty()) latency = Math.max(0,
				Duration.ofNanos(Math.max(0, this.time.nanoTime() - started)).toMillis());
		String terminal = calls.isEmpty() ? "not_called"
				: calls.stream().anyMatch(value -> value.terminal() == CallTerminal.DEADLINE_EXCEEDED)
						? "deadline_exceeded"
						: calls.stream().anyMatch(value -> value.terminal() == CallTerminal.DISPATCH_BLOCKED)
								? "dispatch_blocked"
								: calls.stream().allMatch(value -> value.terminal() == CallTerminal.SUCCESS)
										? "success" : "provider_failure";
		String reason = calls.stream().map(CallRecord::reason).filter(Objects::nonNull)
				.findFirst().orElse(fallbackReason);
		return new StageRecord(stage, terminal, reason, calls.size(), latency);
	}

	private static StageRecord localRecord(Stage stage, String reason) {
		return new StageRecord(stage, "success", reason, 0, 0);
	}

	private static void fillNotRun(Map<Stage, StageRecord> stages, Stage... values) {
		for (Stage stage : values) {
			stages.putIfAbsent(stage, new StageRecord(stage, "not_run", "upstream_terminal", 0, 0));
		}
	}

	private CaseRun caseRun(EvaluationRunProtocol.CaseInput input, PipelinePlan plan,
			CaseState state, Search10ExtractContract.AcquisitionBatch acquisitions,
			MechanicalValidation validation, Search10QualityContract.QualityDecision quality,
			Search10CandidatePolicy.Assessment assessment,
			ReviewMaterial reviewMaterial, Map<Stage, StageRecord> stages, long started,
			DispatchControl control) {
		for (Stage stage : Stage.values()) stages.putIfAbsent(stage,
				new StageRecord(stage, "not_run", "upstream_terminal", 0, 0));
		long elapsed = Duration.ofNanos(Math.max(0, this.time.nanoTime() - started)).toMillis();
		return new CaseRun(input.reportCaseId(), state.terminal(), state.terminalReason(),
				plan.targetSelection().excluded().size(), plan.sourceSelection().selected().size(),
				plan.sourceSelection().excluded().size(),
				exclusionCounts(plan.targetSelection().excluded()),
				exclusionCounts(plan.sourceSelection().excluded()),
				input.branchName() != null, selectedRelations(input, plan, acquisitions),
				acquisitions, validation, quality, assessment,
				reviewMaterial, Map.copyOf(stages), elapsed, control.caseCost(input.reportCaseId()));
	}

	private static Map<ExclusionReason, Long> exclusionCounts(List<ExcludedSource> values) {
		Map<ExclusionReason, Long> result = new EnumMap<>(ExclusionReason.class);
		for (ExclusionReason reason : ExclusionReason.values()) result.put(reason, 0L);
		for (ExcludedSource value : values) result.compute(value.reason(),
				(reason, count) -> count + 1);
		return Map.copyOf(result);
	}

	private static Map<String, BranchRelation> selectedRelations(
			EvaluationRunProtocol.CaseInput input, PipelinePlan plan,
			Search10ExtractContract.AcquisitionBatch acquisitions) {
		if (plan == null) return Map.of();
		TargetProfile target = new TargetProfile(input.target(), input.branchName());
		Map<String, Search10ExtractContract.SourceAcquisition> acquired = new LinkedHashMap<>();
		if (acquisitions != null)
			for (Search10ExtractContract.SourceAcquisition source : acquisitions.sources())
				acquired.put(source.source().document().sourceId(), source);
		Map<String, BranchRelation> result = new LinkedHashMap<>();
		for (SearchSource source : plan.sourceSelection().selected()) {
			Search10ExtractContract.SourceAcquisition evidence = acquired.get(
					source.document().sourceId());
			result.put(source.document().sourceId(), evidence == null
					? branchRelation(target, source)
					: Search10ExtractContract.effectiveBranchRelation(target, evidence));
		}
		return Map.copyOf(result);
	}

	private static String candidateReason(CandidateOutcome outcome) {
		return "candidate_" + outcome.name().toLowerCase(java.util.Locale.ROOT);
	}

	enum Stage {
		MAP_EXTRACT, MAP_FLASH, SEARCH, TARGET_SELECTION, SOURCE_SELECTION, SELECTION_RECOVERY, BASIC_EXTRACT, ADVANCED_EXTRACT,
		FLASH, QUALITY
	}
	enum ReviewMaterial { READY, DISABLED, SAMPLE_CAP, BYTE_CAP, UPSTREAM_TERMINAL }
	enum RunStatus { COMPLETE, STOPPED }
	enum CallTerminal { SUCCESS, PROVIDER_FAILURE, DISPATCH_BLOCKED, DEADLINE_EXCEEDED }
	enum CostKind { ACTUAL, CONSERVATIVE_UPPER_BOUND, UNAVAILABLE }

	record StageRecord(Stage stage, String terminal, String reason, int calls,
			long latencyMillis) {
		StageRecord {
			Objects.requireNonNull(stage);
			terminal = closed(terminal);
			reason = reason == null ? null : closed(reason);
			if (calls < 0 || latencyMillis < 0) throw new IllegalArgumentException("invalid stage metric");
		}
	}

	record CaseRun(String reportCaseId, CaseTerminal terminal, String terminalReason,
			int targetExcludedCount, int selectedSourceCount, int selectionExcludedCount,
			Map<ExclusionReason, Long> targetExclusionReasons,
			Map<ExclusionReason, Long> selectionExclusionReasons,
			boolean targetBranchSpecified, Map<String, BranchRelation> selectedRelations,
			Search10ExtractContract.AcquisitionBatch acquisitions,
			MechanicalValidation validation, Search10QualityContract.QualityDecision quality,
			Search10CandidatePolicy.Assessment assessment,
			ReviewMaterial reviewMaterial, Map<Stage, StageRecord> stages, long elapsedMillis,
			CostSnapshot cost, MapFlow mapFlow) {
		CaseRun(String reportCaseId, CaseTerminal terminal, String terminalReason,
				int targetExcludedCount, int selectedSourceCount, int selectionExcludedCount,
				Map<ExclusionReason, Long> targetExclusionReasons,
				Map<ExclusionReason, Long> selectionExclusionReasons,
				boolean targetBranchSpecified, Map<String, BranchRelation> selectedRelations,
				Search10ExtractContract.AcquisitionBatch acquisitions, MechanicalValidation validation,
				Search10QualityContract.QualityDecision quality, Search10CandidatePolicy.Assessment assessment,
				ReviewMaterial reviewMaterial, Map<Stage, StageRecord> stages, long elapsedMillis, CostSnapshot cost) {
			this(reportCaseId, terminal, terminalReason, targetExcludedCount, selectedSourceCount,
					selectionExcludedCount, targetExclusionReasons, selectionExclusionReasons, targetBranchSpecified,
					selectedRelations, acquisitions, validation, quality, assessment, reviewMaterial, stages,
					elapsedMillis, cost, null);
		}
		CaseRun {
			reportCaseId = closed(reportCaseId);
			Objects.requireNonNull(terminal);
			Objects.requireNonNull(reviewMaterial);
			terminalReason = terminalReason == null ? null : closed(terminalReason);
			targetExclusionReasons = Map.copyOf(targetExclusionReasons);
			selectionExclusionReasons = Map.copyOf(selectionExclusionReasons);
			selectedRelations = Map.copyOf(selectedRelations);
			stages = Map.copyOf(stages);
			if (!targetExclusionReasons.keySet().equals(Set.of(ExclusionReason.values()))
					|| !selectionExclusionReasons.keySet().equals(Set.of(ExclusionReason.values()))
					|| targetExclusionReasons.values().stream().mapToLong(Long::longValue).sum()
							!= targetExcludedCount
					|| selectionExclusionReasons.values().stream().mapToLong(Long::longValue).sum()
							!= selectionExcludedCount
					|| selectedRelations.size() != selectedSourceCount
					|| !stages.keySet().equals(Set.of(Stage.values())) || elapsedMillis < 0)
				throw new IllegalArgumentException("case stage/latency contract is invalid");
		}
		CaseRun withMapFlow(MapFlow flow) {
			return new CaseRun(reportCaseId, terminal, terminalReason, targetExcludedCount, selectedSourceCount,
					selectionExcludedCount, targetExclusionReasons, selectionExclusionReasons, targetBranchSpecified,
					selectedRelations, acquisitions, validation, quality, assessment, reviewMaterial, stages,
					elapsedMillis, cost, flow);
		}
	}

	/** Raw provenance stays transient/private. Durable reporting projects only closed states and counts. */
	record MapFlow(KakaoMapEvidence.Capture capture, MechanicalValidation mapValidation,
			Set<Field> initialMissing, boolean keywordOnly, MapFirstEnrichmentContract.Merge merge,
			MapFirstEnrichmentContract.SearchDiagnostic diagnostic,
			List<Search10ExtractContract.SourceAcquisition> webViews) {
		MapFlow { initialMissing = Set.copyOf(initialMissing); webViews = List.copyOf(webViews); }
		@Override public String toString() { return "MapFlow[provenance=<redacted>]"; }
	}
	record SearchExchange(SearchAcquisition acquisition, MapFirstEnrichmentContract.SearchDiagnostic diagnostic) { }

	record RunResult(RunStatus status, String stopReason, Stage stopStage, String stopTerminal,
			String stoppedCaseId, long stoppedCaseElapsedMillis, Instant startedAt,
			Instant finishedAt, long elapsedMillis, int providerCalls, CostSnapshot cost,
			List<CallRecord> calls, List<CaseRun> cases) {
		RunResult {
			Objects.requireNonNull(status);
			stopReason = stopReason == null ? null : closed(stopReason);
			stopTerminal = stopTerminal == null ? null : closed(stopTerminal);
			stoppedCaseId = stoppedCaseId == null ? null : closed(stoppedCaseId);
			Objects.requireNonNull(startedAt);
			Objects.requireNonNull(finishedAt);
			Objects.requireNonNull(cost);
			calls = List.copyOf(calls);
			cases = List.copyOf(cases);
			if ((status == RunStatus.COMPLETE) != (stopReason == null)
					|| stoppedCaseElapsedMillis < 0)
				throw new IllegalArgumentException("invalid run terminal state");
		}
	}

	interface Gateway extends AutoCloseable {
		SearchAcquisition search(TargetProfile target, DispatchControl control);
		default MapFirstEnrichmentContract.SearchDiagnostic lastSearchDiagnostic() { return null; }
		default SearchExchange search(TargetProfile target, Set<Field> missing, DispatchControl control) {
			throw new IllegalStateException("map-first Search is not connected");
		}
		default Search10ExtractContract.BasicBatch mapExtract(String placeId, DispatchControl control) {
			throw new IllegalStateException("map-first Extract is not connected");
		}
		default EvaluationCandidateAdapter.ModelResponse mapFlash(
				EvaluationCandidateAdapter.Invocation invocation, DispatchControl control) {
			throw new IllegalStateException("map-first Flash is not connected");
		}
		Search10ExtractContract.BasicBatch basicExtract(List<URI> urls, DispatchControl control);
		Search10ExtractContract.AdvancedReply advancedExtract(URI url, DispatchControl control);
		EvaluationCandidateAdapter.ModelResponse flash(EvaluationCandidateAdapter.Invocation invocation,
				DispatchControl control);
		default EvaluationCandidateAdapter.ModelResponse selectSources(
				EvaluationCandidateAdapter.Invocation invocation, DispatchControl control) {
			throw new EvaluationCandidateAdapter.TransportFailure(CandidateOutcome.PROVIDER_FAILURE);
		}
		@Override default void close() { }
	}

	interface EvidenceReviewBundle {
		default void trace(String reportCaseId, String stage, Map<String, Object> event) { }
		ReviewMaterial capture(EvaluationRunProtocol.CaseInput input,
				SearchAcquisition search, PipelinePlan plan,
				Search10ExtractContract.AcquisitionBatch acquisitions, MechanicalValidation validation,
				Search10CandidatePolicy.Assessment assessment);
		default ReviewMaterial captureSearch(EvaluationRunProtocol.CaseInput input,
				SearchAcquisition search, PipelinePlan plan) {
			return ReviewMaterial.DISABLED;
		}
		default ReviewMaterial captureMapFirst(EvaluationRunProtocol.CaseInput input,
				SearchAcquisition search, PipelinePlan plan, Search10ExtractContract.AcquisitionBatch acquisitions,
				MechanicalValidation validation, Search10CandidatePolicy.Assessment assessment, MapFlow flow) {
			return ReviewMaterial.DISABLED;
		}
		static EvidenceReviewBundle none() {
			return (input, search, plan, acquisitions, validation, assessment) -> ReviewMaterial.DISABLED;
		}
	}

	interface RuntimeTime {
		Instant now();
		long nanoTime();
		void await(Duration duration);
	}

	private static final class SystemRuntimeTime implements RuntimeTime {
		@Override public Instant now() { return Instant.now(); }
		@Override public long nanoTime() { return System.nanoTime(); }
		@Override public void await(Duration duration) {
			try { Thread.sleep(duration); }
			catch (InterruptedException failure) {
				Thread.currentThread().interrupt();
				throw new TransportTimedOut();
			}
		}
	}

	private final class CoordinatorTime implements Search10ExtractContract.TimeSource {
		private final DispatchControl control;
		private CoordinatorTime(DispatchControl control) { this.control = control; }
		@Override public Instant now() { return EvaluationRunner.this.time.now(); }
		@Override public void await(Duration duration) {
			this.control.checkpoint(Stage.ADVANCED_EXTRACT);
			if (duration.compareTo(this.control.remaining()) >= 0)
				throw new DeadlineExceeded(Stage.ADVANCED_EXTRACT, "operational_deadline");
			EvaluationRunner.this.time.await(duration);
			this.control.checkpoint(Stage.ADVANCED_EXTRACT);
		}
	}

	@FunctionalInterface
	interface DispatchAction<T> { DispatchReply<T> invoke(Duration timeout) throws Exception; }

	record DispatchReply<T>(T value, Optional<BigDecimal> actualCostUsd,
			CallTerminal terminal, String reason) {
		DispatchReply {
			actualCostUsd = Objects.requireNonNull(actualCostUsd)
					.map(EvaluationRunProtocol::ceilUsd);
			Objects.requireNonNull(terminal);
			reason = reason == null ? null : closed(reason);
			if (actualCostUsd.isPresent() && actualCostUsd.get().signum() < 0)
				throw new IllegalArgumentException("negative provider cost");
			actualCostUsd = actualCostUsd.filter(cost -> cost.signum() > 0);
		}
		static <T> DispatchReply<T> success(T value, Optional<BigDecimal> actualCost) {
			return new DispatchReply<>(value, actualCost, CallTerminal.SUCCESS, null);
		}
	}

	record CallRecord(String reportCaseId, Stage stage, EvaluationRunProtocol.Operation operation,
			CallTerminal terminal, String reason, long latencyMillis, CostKind costKind,
			BigDecimal chargedUsd, BigDecimal knownActualUsd) {
		CallRecord {
			reportCaseId = reportCaseId == null ? "unbound" : closed(reportCaseId);
			Objects.requireNonNull(stage);
			Objects.requireNonNull(operation);
			Objects.requireNonNull(terminal);
			reason = reason == null ? null : closed(reason);
			Objects.requireNonNull(costKind);
			chargedUsd = EvaluationRunProtocol.ceilUsd(chargedUsd);
			knownActualUsd = EvaluationRunProtocol.ceilUsd(knownActualUsd);
		}
	}

	record CostSnapshot(CostKind kind, BigDecimal chargedUsd, BigDecimal knownActualUsd) { }

	static final class DispatchControl {
		private final EvaluationRunProtocol.Authority authority;
		private final Instant deadline;
		private final RuntimeTime time;
		private final List<CallRecord> calls = new ArrayList<>();
		private BigDecimal reserved = BigDecimal.ZERO;
		private BigDecimal actual = BigDecimal.ZERO;
		private int admittedCalls;
		private String reportCaseId;

		DispatchControl(EvaluationRunProtocol.Authority authority, Instant started,
				RuntimeTime time) {
			this.authority = Objects.requireNonNull(authority);
			this.deadline = started.plus(authority.operationalTimeout());
			this.time = Objects.requireNonNull(time);
		}

		synchronized void beginCase(String value) { this.reportCaseId = closed(value); }

		<T> T dispatch(Stage stage, EvaluationRunProtocol.Operation operation,
				EvaluationRunProtocol.OperationBinding actualBinding, DispatchAction<T> action) {
			Objects.requireNonNull(action);
			EvaluationRunProtocol.OperationBinding approved = this.authority.operations().get(operation);
			long started = this.time.nanoTime();
			Duration timeout;
			boolean deadlineOwned;
			synchronized (this) {
				checkpoint(stage);
				if (!approved.equals(actualBinding))
					throw blocked(stage, "dispatch_identity_mismatch");
				if (!this.authority.terms().allConfirmed())
					throw blocked(stage, "privacy_authority_missing");
				if (this.admittedCalls >= this.authority.callCap())
					throw blocked(stage, "call_cap_exhausted");
				BigDecimal next = this.reserved.add(approved.maximumUsdPerCall());
				if (next.compareTo(this.authority.attemptBudgetUsd()) > 0
						|| next.compareTo(this.authority.availableCreditsUsd()) > 0)
					throw blocked(stage, "budget_exhausted");
				this.reserved = next;
				this.admittedCalls++;
				Duration remaining = remaining();
				deadlineOwned = remaining.compareTo(approved.timeout()) <= 0;
				timeout = deadlineOwned ? remaining : approved.timeout();
			}

			DispatchReply<T> reply;
			try {
				reply = Objects.requireNonNull(action.invoke(timeout), "dispatch reply");
			}
			catch (TransportTimedOut timeoutFailure) {
				CallTerminal terminal = deadlineOwned || !this.time.now().isBefore(this.deadline)
						? CallTerminal.DEADLINE_EXCEEDED : CallTerminal.PROVIDER_FAILURE;
				settle(stage, operation, terminal,
						terminal == CallTerminal.DEADLINE_EXCEEDED
								? "operational_deadline" : "provider_timeout",
						Optional.empty(), approved.maximumUsdPerCall(), started);
				if (terminal == CallTerminal.DEADLINE_EXCEEDED)
					throw new DeadlineExceeded(stage, "operational_deadline");
				throw new ProviderCallFailure("provider_timeout");
			}
			catch (DispatchStop stopped) { throw stopped; }
			catch (Exception failure) {
				settle(stage, operation, CallTerminal.PROVIDER_FAILURE, "transport_failure",
						Optional.empty(), approved.maximumUsdPerCall(), started);
				throw new ProviderCallFailure("transport_failure");
			}
			if (!this.time.now().isBefore(this.deadline)) {
				settle(stage, operation, CallTerminal.DEADLINE_EXCEEDED,
						"operational_deadline", reply.actualCostUsd(),
						approved.maximumUsdPerCall(), started);
				throw new DeadlineExceeded(stage, "operational_deadline");
			}
			boolean overMaximum = reply.actualCostUsd().isPresent()
					&& reply.actualCostUsd().get().compareTo(approved.maximumUsdPerCall()) > 0;
			settle(stage, operation,
					overMaximum ? CallTerminal.DISPATCH_BLOCKED : reply.terminal(),
					overMaximum ? "actual_cost_exceeds_approved_maximum" : reply.reason(),
					reply.actualCostUsd(), approved.maximumUsdPerCall(), started);
			if (overMaximum)
				throw new DispatchBlocked(stage, "actual_cost_exceeds_approved_maximum");
			return reply.value();
		}

		private synchronized DispatchBlocked blocked(Stage stage, String reason) {
			return new DispatchBlocked(stage, reason);
		}
		synchronized String reportCaseId() { return this.reportCaseId; }

		private synchronized void settle(Stage stage, EvaluationRunProtocol.Operation operation,
				CallTerminal terminal, String reason, Optional<BigDecimal> actualCost,
				BigDecimal maximum, long started) {
			BigDecimal charged = maximum;
			CostKind kind = CostKind.CONSERVATIVE_UPPER_BOUND;
			BigDecimal known = BigDecimal.ZERO;
			if (actualCost.isPresent()) {
				BigDecimal value = actualCost.get();
				this.reserved = this.reserved.subtract(maximum).add(value);
				this.actual = this.actual.add(value);
				charged = value;
				known = value;
				kind = CostKind.ACTUAL;
			}
			long elapsed = Duration.ofNanos(Math.max(0, this.time.nanoTime() - started)).toMillis();
			this.calls.add(new CallRecord(this.reportCaseId, stage, operation, terminal, reason,
					elapsed, kind, charged, known));
		}

		synchronized void checkpoint(Stage stage) {
			if (!this.time.now().isBefore(this.deadline))
				throw new DeadlineExceeded(stage, "operational_deadline");
		}
		synchronized Duration remaining() {
			Duration value = Duration.between(this.time.now(), this.deadline);
			return value.isNegative() || value.isZero() ? Duration.ofNanos(1) : value;
		}
		Instant deadline() { return this.deadline; }
		synchronized int callCount() { return this.admittedCalls; }
		synchronized int callRecordCount() { return this.calls.size(); }
		synchronized List<CallRecord> callRecords() { return List.copyOf(this.calls); }
		synchronized List<CallRecord> callRecordsSince(int index) {
			return List.copyOf(this.calls.subList(index, this.calls.size()));
		}
		synchronized CostSnapshot costSnapshot() { return cost(this.calls); }
		synchronized CostSnapshot caseCost(String caseId) {
			return cost(this.calls.stream().filter(value -> value.reportCaseId().equals(caseId)).toList());
		}
		private static CostSnapshot cost(List<CallRecord> records) {
			BigDecimal charged = records.stream().map(CallRecord::chargedUsd)
					.reduce(BigDecimal.ZERO, BigDecimal::add);
			BigDecimal actual = records.stream().map(CallRecord::knownActualUsd)
					.reduce(BigDecimal.ZERO, BigDecimal::add);
			CostKind kind = records.isEmpty() ? CostKind.UNAVAILABLE
					: records.stream().allMatch(value -> value.costKind() == CostKind.ACTUAL)
							? CostKind.ACTUAL : CostKind.CONSERVATIVE_UPPER_BOUND;
			return new CostSnapshot(kind, EvaluationRunProtocol.ceilUsd(charged),
					EvaluationRunProtocol.ceilUsd(actual));
		}
	}

	private static final class DeferredStop {
		private DispatchStop value;
		void remember(DispatchStop stop) { if (this.value == null) this.value = stop; }
		void mark(Map<Stage, StageRecord> stages) {
			if (this.value == null) return;
			StageRecord current = stages.get(this.value.stage());
			stages.put(this.value.stage(), new StageRecord(this.value.stage(),
					this.value instanceof DeadlineExceeded
							? "deadline_exceeded" : "dispatch_blocked",
					this.value.reason(), current == null ? 0 : current.calls(),
					current == null ? 0 : current.latencyMillis()));
		}
		void rethrow() { if (this.value != null) throw this.value; }
	}

	static class DispatchStop extends RuntimeException {
		private final Stage stage;
		private final String reason;
		DispatchStop(Stage stage, String reason) {
			super(reason, null, false, false);
			this.stage = Objects.requireNonNull(stage);
			this.reason = closed(reason);
		}
		Stage stage() { return this.stage; }
		String reason() { return this.reason; }
	}
	static final class DispatchBlocked extends DispatchStop {
		DispatchBlocked(Stage stage, String reason) { super(stage, reason); }
	}
	static final class DeadlineExceeded extends DispatchStop {
		DeadlineExceeded(Stage stage, String reason) { super(stage, reason); }
	}
	static final class CaseStopped extends DispatchStop {
		private final CaseRun caseRun;
		private final boolean deadline;
		CaseStopped(DispatchStop stopped, CaseRun caseRun) {
			super(stopped.stage(), stopped.reason());
			this.caseRun = Objects.requireNonNull(caseRun);
			this.deadline = stopped instanceof DeadlineExceeded;
		}
		CaseRun caseRun() { return this.caseRun; }
		boolean deadline() { return this.deadline; }
	}
	static final class ProviderCallFailure extends RuntimeException {
		ProviderCallFailure(String reason) { super(reason, null, false, false); }
	}
	static final class TransportTimedOut extends RuntimeException { }

	private static String closed(String value) {
		if (value == null || !value.matches("[A-Za-z0-9._:-]{1,160}"))
			throw new IllegalArgumentException("invalid closed token");
		return value;
	}
}
