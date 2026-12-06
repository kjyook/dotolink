package com.pinpop.placeresolution.livecalibration;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import com.pinpop.modelinference.application.port.in.ModelInvocationObservation;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CleanupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;

/** Thread-safe write-ahead accounting and timing state for the single sequential live run. */
final class LiveCalibrationRunState {

	enum Provider {
		APIFY,
		GEMINI,
		KAKAO
	}

	enum ApifyStage {
		ACQUISITION,
		CLEANUP
	}

	record Dispatch(
			long id,
			Provider provider,
			ApifyStage apifyStage,
			long startedNanos,
			boolean lookupTaskTracked) {
	}

	private final LiveCalibrationProtocol.ExecutionBinding binding;
	private final String sourceRef;
	private final LiveCalibrationFileStore store;
	private final LongSupplier nanoTime;
	private final List<LiveCalibrationReport.RequestRow> terminalRows = new ArrayList<>();
	private final EnumSet<LiveCalibrationReport.Reason> rootFailures =
			EnumSet.noneOf(LiveCalibrationReport.Reason.class);
	private LiveCalibrationReport.Calls cumulative = new LiveCalibrationReport.Calls(0, 0, 0);
	private Attempt current;
	private boolean writeFailed;
	private long nextDispatchId;

	LiveCalibrationRunState(
			LiveCalibrationProtocol.ExecutionBinding binding,
			String sourceRef,
			LiveCalibrationFileStore store,
			LongSupplier nanoTime) {
		this.binding = Objects.requireNonNull(binding, "binding");
		this.sourceRef = Objects.requireNonNull(sourceRef, "sourceRef");
		this.store = Objects.requireNonNull(store, "store");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
	}

	synchronized void beginAttempt(String caseId, int round, int ordinal) {
		if (this.current != null || ordinal != this.terminalRows.size() + 1) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		this.current = new Attempt(caseId, round, ordinal);
		commitRunning();
	}

	synchronized void beforeResolution() {
		requireDispatchAllowed();
		this.current.start(this.nanoTime.getAsLong());
	}

	synchronized void afterResolution() {
		requireCurrent();
		while (this.current.trackedKakaoTasks > 0) {
			try {
				wait();
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw failure(LiveCalibrationReport.Reason.CANCELLED);
			}
		}
		long ended = this.nanoTime.getAsLong();
		if (this.current.startedNanos == null || this.current.resolutionEnd != null
				|| ended < this.current.startedNanos || !this.current.activeDispatches.isEmpty()) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		this.current.resolutionEnd = ended;
	}

	synchronized void commitInitial() {
		if (this.current != null || !this.terminalRows.isEmpty()) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		commitRunning();
	}

	synchronized Dispatch beforeApify(ApifyStage stage, boolean actorCreate) {
		if (stage == ApifyStage.CLEANUP) {
			requireCurrent();
		}
		else {
			requireDispatchAllowed();
		}
		if (actorCreate) {
			if (this.cumulative.apifyActorCreate()
					>= LiveCalibrationProtocol.APIFY_CALL_CAP
					|| this.current.calls.apifyActorCreate() >= 1) {
				throw failure(LiveCalibrationReport.Reason.CALL_CAP_EXCEEDED);
			}
			this.cumulative = this.cumulative.plus(new LiveCalibrationReport.Calls(1, 0, 0));
			this.current.calls = this.current.calls.plus(new LiveCalibrationReport.Calls(1, 0, 0));
			commitRunning();
		}
		long started = this.nanoTime.getAsLong();
		this.current.startApify(stage, started);
		Dispatch result = dispatch(Provider.APIFY, stage, started);
		this.current.activeApify++;
		return result;
	}

	synchronized Dispatch beforeGemini() {
		requireDispatchAllowed();
		if (this.current.cleanupEnd == null || this.current.activeApify != 0) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		if (this.cumulative.gemini() >= LiveCalibrationProtocol.GEMINI_CALL_CAP
				|| this.current.calls.gemini() >= 1) {
			throw failure(LiveCalibrationReport.Reason.CALL_CAP_EXCEEDED);
		}
		this.cumulative = this.cumulative.plus(new LiveCalibrationReport.Calls(0, 1, 0));
		this.current.calls = this.current.calls.plus(new LiveCalibrationReport.Calls(0, 1, 0));
		commitRunning();
		long started = this.nanoTime.getAsLong();
		if (this.current.geminiStart != null
				|| started < this.current.cleanupEnd) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		this.current.geminiStart = started;
		Dispatch result = dispatch(Provider.GEMINI, null, started);
		this.current.activeGemini++;
		return result;
	}

	synchronized Dispatch beforeKakao() {
		requireDispatchAllowed();
		if (this.current.geminiEnd == null || this.current.activeGemini != 0) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		if (this.cumulative.kakao() >= LiveCalibrationProtocol.KAKAO_CALL_CAP
				|| this.current.calls.kakao() >= LiveCalibrationProtocol.KAKAO_CALLS_PER_REQUEST
				|| this.current.activeKakao >= PlaceResolutionContract.LOOKUP_CONCURRENCY) {
			throw failure(LiveCalibrationReport.Reason.CALL_CAP_EXCEEDED);
		}
		this.cumulative = this.cumulative.plus(new LiveCalibrationReport.Calls(0, 0, 1));
		this.current.calls = this.current.calls.plus(new LiveCalibrationReport.Calls(0, 0, 1));
		commitRunning();
		boolean trackedLookupTask = LiveCalibrationLookupExecutor.markCurrentTaskDispatched();
		long started = this.nanoTime.getAsLong();
		if (started < this.current.geminiEnd) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		this.current.kakaoStarts.add(started);
		this.current.kakaoPhaseStart = this.current.kakaoPhaseStart == null
				? started
				: Math.min(this.current.kakaoPhaseStart, started);
		Dispatch result = dispatch(Provider.KAKAO, null, started, trackedLookupTask);
		this.current.activeKakao++;
		if (trackedLookupTask) {
			this.current.trackedKakaoTasks++;
		}
		return result;
	}

	synchronized void after(Dispatch dispatch, boolean exchangeSucceeded) {
		requireCurrent();
		if (dispatch == null || !this.current.activeDispatches.remove(dispatch.id)) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		long ended = this.nanoTime.getAsLong();
		if (ended < dispatch.startedNanos) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		this.current.allProviderExchangesSucceeded &= exchangeSucceeded;
		switch (dispatch.provider) {
			case APIFY -> {
				if (this.current.activeApify < 1) {
					throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
				}
				this.current.activeApify--;
				this.current.endApify(dispatch.apifyStage, ended);
			}
			case GEMINI -> {
				if (this.current.geminiEnd != null || this.current.activeGemini != 1) {
					throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
				}
				this.current.activeGemini--;
				this.current.geminiEnd = ended;
			}
			case KAKAO -> {
				if (this.current.activeKakao < 1) {
					throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
				}
				this.current.activeKakao--;
				this.current.kakaoDurations.add(millis(dispatch.startedNanos, ended));
				if (!dispatch.lookupTaskTracked) {
					this.current.kakaoPhaseEnd = this.current.kakaoPhaseEnd == null
							? ended
							: Math.max(this.current.kakaoPhaseEnd, ended);
				}
			}
		}
	}

	synchronized void kakaoTaskTerminal() {
		requireCurrent();
		if (this.current.kakaoPhaseStart == null || this.current.trackedKakaoTasks < 1) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		long ended = this.nanoTime.getAsLong();
		if (ended < this.current.kakaoPhaseStart) {
			this.current.trackedKakaoTasks--;
			notifyAll();
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		this.current.kakaoPhaseEnd = this.current.kakaoPhaseEnd == null
				? ended
				: Math.max(this.current.kakaoPhaseEnd, ended);
		this.current.trackedKakaoTasks--;
		notifyAll();
	}

	synchronized void recordGeminiObservation(ModelInvocationObservation observation) {
		requireCurrent();
		if (observation.callCount() != this.current.calls.gemini()) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		this.current.tokens = new LiveCalibrationReport.TokenUsage(
				observation.promptTokenCount(), observation.candidatesTokenCount(),
				observation.totalTokenCount(), observation.thoughtsTokenCount());
	}

	synchronized void finish(ResolvePlaceCandidatesResult result, LiveCalibrationReport.Reason forced) {
		requireCurrent();
		long fallback = this.nanoTime.getAsLong();
		long started = this.current.startedNanos == null ? fallback : this.current.startedNanos;
		long ended = this.current.resolutionEnd == null ? fallback : this.current.resolutionEnd;
		if (ended < started || !this.current.activeDispatches.isEmpty()) {
			forced = LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID;
		}
		PlaceCandidateResolutionResponse response = result instanceof ResolvePlaceCandidatesResult.Resolved resolved
				? resolved.response()
				: null;
		Derived responseDerived = derive(response, ended);
		if (forced != null) {
			this.rootFailures.add(forced);
		}
		Derived derived = responseDerived.outcome == LiveCalibrationReport.RowOutcome.INELIGIBLE_PROVIDER
				? responseDerived
				: forced == null ? responseDerived : forced(forced);
		LiveCalibrationReport.RequestRow row = new LiveCalibrationReport.RequestRow(
				this.current.caseId,
				this.current.round,
				this.current.ordinal,
				LiveCalibrationReport.RowState.TERMINAL,
				derived.outcome,
				response == null ? null : response.status().name(),
				response == null || response.reasonCode() == null ? null : response.reasonCode().name(),
				derived.reason,
				this.current.apifyDuration(ApifyStage.ACQUISITION),
				this.current.apifyDuration(ApifyStage.CLEANUP),
				this.current.geminiDuration(),
					this.current.sortedKakaoDurations(),
				this.current.kakaoPhaseDuration(),
				millis(started, ended),
				this.current.calls,
				this.current.tokens);
		this.terminalRows.add(row);
		this.current = null;
		commitRunning();
	}

	synchronized LiveCalibrationReport.Report finishRun() {
		if (this.current != null) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		LiveCalibrationReport.Report report = LiveCalibrationReport.terminal(
				this.binding, this.sourceRef, List.copyOf(this.terminalRows),
				this.cumulative, Set.copyOf(this.rootFailures));
		commit(report);
		return report;
	}

	synchronized void addRootFailure(LiveCalibrationReport.Reason reason) {
		this.rootFailures.add(reason);
	}

	synchronized void signalStop(LiveCalibrationReport.Reason reason) {
		this.rootFailures.add(reason);
		if (this.current != null) {
			this.current.cancelled.set(true);
		}
	}

	synchronized boolean hasTerminalFailure() {
		return !this.rootFailures.isEmpty();
	}

	synchronized boolean lastAttemptEligible() {
		return this.current == null
				&& !this.terminalRows.isEmpty()
				&& this.terminalRows.getLast().outcome()
						== LiveCalibrationReport.RowOutcome.ELIGIBLE
				&& this.rootFailures.isEmpty();
	}

	synchronized int attemptedCount() {
		return this.terminalRows.size() + (this.current == null ? 0 : 1);
	}

	boolean killSwitchTriggered() {
		return this.store.killSwitchTriggered();
	}

	private void requireDispatchAllowed() {
		requireCurrent();
		if (this.writeFailed) {
			throw failure(LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED);
		}
		try {
			this.store.verifyCurrentReport();
			if (this.store.killSwitchTriggered()) {
				throw failure(LiveCalibrationReport.Reason.OPERATOR_KILL_SWITCH);
			}
		}
		catch (LiveCalibrationFileStore.StoreFailure storeFailure) {
			throw failure(LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED);
		}
		if (this.current.cancelled.get()) {
			throw failure(LiveCalibrationReport.Reason.CANCELLED);
		}
	}

	private Derived derive(PlaceCandidateResolutionResponse response, long terminalNanos) {
		if (response == null) {
			return protocol(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		ResolutionStatus status = response.status();
		ResolutionReasonCode reason = response.reasonCode();
		if (response.cleanup().status() == CleanupStatus.FAILED) {
			return provider(reason == ResolutionReasonCode.PROVIDER_CLEANUP_UNCONFIRMED
					? LiveCalibrationReport.Reason.CLEANUP_UNCONFIRMED
					: LiveCalibrationReport.Reason.CLEANUP_FAILED);
		}
		LiveCalibrationReport.Reason stageFailure = providerStageFailure(response);
		if (stageFailure != null) {
			return provider(stageFailure);
		}
		if (status == ResolutionStatus.RATE_LIMITED) {
			return provider(LiveCalibrationReport.Reason.PROVIDER_RATE_LIMITED);
		}
		if (status == ResolutionStatus.TIMED_OUT) {
			return reason == ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED
					? protocol(LiveCalibrationReport.Reason.REQUEST_DEADLINE_EXCEEDED)
					: provider(LiveCalibrationReport.Reason.PROVIDER_TIMED_OUT);
		}
		if (status == ResolutionStatus.FAILED) {
			return provider(LiveCalibrationReport.Reason.PROVIDER_FAILED);
		}
		boolean requiredTimings = this.current.apifyDuration(ApifyStage.ACQUISITION) != null
				&& this.current.apifyDuration(ApifyStage.CLEANUP) != null
				&& this.current.geminiDuration() != null
				&& !this.current.kakaoDurations.isEmpty()
				&& this.current.kakaoPhaseDuration() != null
				&& this.current.calls.apifyActorCreate() == 1
				&& this.current.calls.gemini() == 1
				&& this.current.calls.kakao() == this.current.kakaoDurations.size()
				&& this.current.hasValidTimeline(terminalNanos);
		if ((status == ResolutionStatus.READY || status == ResolutionStatus.PARTIAL
				|| status == ResolutionStatus.NO_CANDIDATE)
				&& response.cleanup().status() == CleanupStatus.SUCCEEDED
				&& requiredTimings && this.current.allProviderExchangesSucceeded) {
			return new Derived(LiveCalibrationReport.RowOutcome.ELIGIBLE, null);
		}
		return protocol(this.current.kakaoDurations.isEmpty()
				? LiveCalibrationReport.Reason.KAKAO_NOT_DISPATCHED
				: LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
	}

	private static LiveCalibrationReport.Reason providerStageFailure(
			PlaceCandidateResolutionResponse response) {
		List<String> statuses = new ArrayList<>();
		statuses.add(response.acquisition().status().name());
		statuses.add(response.contextExtraction().status().name());
		response.places().forEach(place -> statuses.add(place.lookup().status().name()));
		if (statuses.contains("RATE_LIMITED")) {
			return LiveCalibrationReport.Reason.PROVIDER_RATE_LIMITED;
		}
		if (statuses.contains("TIMED_OUT")) {
			return LiveCalibrationReport.Reason.PROVIDER_TIMED_OUT;
		}
		if (statuses.contains("FAILED")) {
			return LiveCalibrationReport.Reason.PROVIDER_FAILED;
		}
		return null;
	}

	private static Derived provider(LiveCalibrationReport.Reason reason) {
		return new Derived(LiveCalibrationReport.RowOutcome.INELIGIBLE_PROVIDER, reason);
	}

	private static Derived forced(LiveCalibrationReport.Reason reason) {
		return switch (reason) {
			case PROVIDER_RATE_LIMITED, PROVIDER_TIMED_OUT, PROVIDER_FAILED,
					CLEANUP_FAILED, CLEANUP_UNCONFIRMED -> provider(reason);
			default -> protocol(reason);
		};
	}

	private static Derived protocol(LiveCalibrationReport.Reason reason) {
		return new Derived(LiveCalibrationReport.RowOutcome.INELIGIBLE_PROTOCOL, reason);
	}

	private void commitRunning() {
		List<LiveCalibrationReport.RequestRow> rows = new ArrayList<>(this.terminalRows);
		if (this.current != null) {
			rows.add(this.current.runningRow());
		}
		commit(LiveCalibrationReport.running(this.binding, this.sourceRef, rows, this.cumulative));
	}

	private void commit(LiveCalibrationReport.Report report) {
		try {
			this.store.commit(report.canonicalBytes());
		}
		catch (LiveCalibrationFileStore.StoreFailure storeFailure) {
			this.writeFailed = true;
			throw failure(LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED);
		}
	}

	private void requireCurrent() {
		if (this.current == null) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
	}

	private Dispatch dispatch(Provider provider, ApifyStage stage, long started) {
		return dispatch(provider, stage, started, false);
	}

	private Dispatch dispatch(
			Provider provider,
			ApifyStage stage,
			long started,
			boolean lookupTaskTracked) {
		Dispatch dispatch = new Dispatch(
				++this.nextDispatchId, provider, stage, started, lookupTaskTracked);
		if (!this.current.activeDispatches.add(dispatch.id)) {
			throw failure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		return dispatch;
	}

	private StateFailure failure(LiveCalibrationReport.Reason reason) {
		this.rootFailures.add(reason);
		if (this.current != null) {
			this.current.cancelled.set(true);
		}
		return new StateFailure(reason);
	}

	private static long millis(long started, long ended) {
		if (ended < started) {
			throw new StateFailure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		return (ended - started) / 1_000_000L;
	}

	AtomicBoolean cancellationSignal() {
		synchronized (this) {
			requireCurrent();
			return this.current.cancelled;
		}
	}

	private record Derived(
			LiveCalibrationReport.RowOutcome outcome,
			LiveCalibrationReport.Reason reason) {
	}

	private static final class Attempt {

		private final String caseId;
		private final int round;
		private final int ordinal;
		private Long startedNanos;
		private Long resolutionEnd;
		private final AtomicBoolean cancelled = new AtomicBoolean();
		private LiveCalibrationReport.Calls calls = new LiveCalibrationReport.Calls(0, 0, 0);
		private LiveCalibrationReport.TokenUsage tokens = LiveCalibrationReport.TokenUsage.absent();
		private Long acquisitionStart;
		private Long acquisitionEnd;
		private Long cleanupStart;
		private Long cleanupEnd;
		private Long geminiStart;
		private Long geminiEnd;
		private final List<Long> kakaoStarts = new ArrayList<>();
		private final List<Long> kakaoDurations = new ArrayList<>();
		private final Set<Long> activeDispatches = new HashSet<>();
		private int activeApify;
		private int activeGemini;
		private int activeKakao;
		private int trackedKakaoTasks;
		private Long kakaoPhaseStart;
		private Long kakaoPhaseEnd;
		private boolean allProviderExchangesSucceeded = true;

		private Attempt(String caseId, int round, int ordinal) {
			this.caseId = caseId;
			this.round = round;
			this.ordinal = ordinal;
		}

		private void start(long startedNanos) {
			if (this.startedNanos != null) {
				throw new StateFailure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
			}
			this.startedNanos = startedNanos;
		}

		private void startApify(ApifyStage stage, long started) {
			if (this.startedNanos == null || started < this.startedNanos || this.activeApify != 0
					|| this.activeGemini != 0 || this.activeKakao != 0) {
				throw new StateFailure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
			}
			if (stage == ApifyStage.ACQUISITION) {
				if (this.cleanupStart != null || this.geminiStart != null
						|| this.acquisitionEnd != null && started < this.acquisitionEnd) {
					throw new StateFailure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
				}
				this.acquisitionStart = this.acquisitionStart == null
						? started : Math.min(this.acquisitionStart, started);
			}
			else {
				if (this.acquisitionEnd == null || this.geminiStart != null
						|| started < this.acquisitionEnd
						|| this.cleanupEnd != null && started < this.cleanupEnd) {
					throw new StateFailure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
				}
				this.cleanupStart = this.cleanupStart == null
						? started : Math.min(this.cleanupStart, started);
			}
		}

		private void endApify(ApifyStage stage, long ended) {
			if (stage == ApifyStage.ACQUISITION) {
				this.acquisitionEnd = this.acquisitionEnd == null
						? ended : Math.max(this.acquisitionEnd, ended);
			}
			else {
				this.cleanupEnd = this.cleanupEnd == null
						? ended : Math.max(this.cleanupEnd, ended);
			}
		}

		private Long apifyDuration(ApifyStage stage) {
			Long start = stage == ApifyStage.ACQUISITION ? this.acquisitionStart : this.cleanupStart;
			Long end = stage == ApifyStage.ACQUISITION ? this.acquisitionEnd : this.cleanupEnd;
			return start == null || end == null ? null : millis(start, end);
		}

		private Long geminiDuration() {
			return this.geminiStart == null || this.geminiEnd == null
					? null : millis(this.geminiStart, this.geminiEnd);
		}

		private Long kakaoPhaseDuration() {
			return this.kakaoPhaseStart == null || this.kakaoPhaseEnd == null
					? null : millis(this.kakaoPhaseStart, this.kakaoPhaseEnd);
		}

		private List<Long> sortedKakaoDurations() {
			return this.kakaoDurations.stream().sorted().toList();
		}

		private boolean hasValidTimeline(long terminalNanos) {
			if (this.startedNanos == null
					|| this.resolutionEnd == null || terminalNanos != this.resolutionEnd
					|| this.activeApify != 0 || this.activeGemini != 0 || this.activeKakao != 0) {
				return false;
			}
			if (!ordered(this.startedNanos, this.acquisitionStart, this.acquisitionEnd,
					this.cleanupStart, this.cleanupEnd, this.geminiStart, this.geminiEnd)) {
				return false;
			}
			if (this.kakaoStarts.stream().anyMatch(start -> start < this.geminiEnd)
					|| this.kakaoPhaseStart == null || this.kakaoPhaseEnd == null
					|| this.kakaoPhaseStart < this.geminiEnd
					|| this.kakaoPhaseEnd < this.kakaoPhaseStart
					|| this.resolutionEnd < this.kakaoPhaseEnd) {
				return false;
			}
			return true;
		}

		private static boolean ordered(Long... values) {
			for (int index = 0; index < values.length; index++) {
				if (values[index] == null
						|| index > 0 && values[index] < values[index - 1]) {
					return false;
				}
			}
			return true;
		}

		private LiveCalibrationReport.RequestRow runningRow() {
			return new LiveCalibrationReport.RequestRow(
					this.caseId, this.round, this.ordinal,
					LiveCalibrationReport.RowState.RUNNING, null, null, null, null,
					apifyDuration(ApifyStage.ACQUISITION),
					apifyDuration(ApifyStage.CLEANUP), geminiDuration(),
					sortedKakaoDurations(), kakaoPhaseDuration(), null,
					this.calls, this.tokens);
		}
	}

	static final class StateFailure extends RuntimeException {

		private final LiveCalibrationReport.Reason reason;

		StateFailure(LiveCalibrationReport.Reason reason) {
			super(reason.name());
			this.reason = reason;
		}

		LiveCalibrationReport.Reason reason() {
			return this.reason;
		}

		@Override
		public synchronized Throwable fillInStackTrace() {
			return this;
		}
	}
}
