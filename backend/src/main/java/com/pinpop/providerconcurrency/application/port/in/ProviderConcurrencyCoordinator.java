package com.pinpop.providerconcurrency.application.port.in;

public interface ProviderConcurrencyCoordinator extends AutoCloseable {

    default void recordVerifiedDirectSource(VerifiedDirectSourceAdmission command) {
        throw new IllegalStateException("direct source concurrency is unavailable");
    }

    enum SourceOcrTrigger { VERIFIED_EMPTY, NO_SUPPORTED_PLACE, DECLARED_COUNT_SHORTFALL, TIKTOK_VERIFIED_COUNT_SHORTFALL }

    /** Reserve at most one supplemental Gemini phase on an existing direct-source request. */
    default boolean openSourceOcrPhase(AdmissionLease lease, SourceOcrTrigger trigger) {
        return false;
    }

    default void activateNaverDiscovery(AdmissionLease lease, NaverDiscoveryMode mode) {
        throw new IllegalStateException("Naver discovery concurrency is unavailable");
    }

    /** Resolve only an active day-recommendation lease owned by this coordinator. */
    default AdmissionLease requireDayRecommendation(java.util.UUID admissionId) {
        throw new IllegalStateException("day recommendation admission unavailable");
    }

	AdmissionResult acquireRequest(RequestAdmissionCommand command);

	StageAdmissionResult acquireStage(StageAdmissionCommand command);

	StageAdmissionResult tryAcquireStage(StageAdmissionCommand command);

	void recordStageBypass(StageBypassCommand command);

	DispatcherWorkerLease registerDispatcherWorker();

	void recordCleanupTerminal(
			AdmissionLease requestLease,
			String outcome,
			String reason);

	void recordTaskSnapshot(
			ProviderRoute route,
			long pending,
			long logicalLanes,
			long submitted,
			long live,
			long runnable);

	void recordRequestTaskSnapshot(
			AdmissionLease requestLease,
			long pending,
			long logicalLanes,
			long activeExecutions);

	void recordCancellationResidual(AdmissionLease requestLease);

	void recordCancellationRemoval(
			AdmissionLease requestLease, ProviderStage stage, AdmissionOutcome outcome);

	default void recordCancellationRemoval(
			AdmissionLease requestLease,
			ProviderStage stage,
			AdmissionOutcome outcome,
			long waitStartedNanos) {
		recordCancellationRemoval(requestLease, stage, outcome);
	}

	@Override
	void close();
}
