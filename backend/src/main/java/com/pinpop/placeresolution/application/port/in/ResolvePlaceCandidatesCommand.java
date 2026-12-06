package com.pinpop.placeresolution.application.port.in;

import java.time.Duration;

/** Raw application command; HTTP decoding remains in the later inbound-adapter work. */
public record ResolvePlaceCandidatesCommand(
		String requestId,
		String rawUrl,
		CancellationSignal cancellation,
		Duration requestBudget, StageObserver stageObserver, PlaceResolutionProgressObserver progressObserver,
        SourcePipelineObserver pipelineObserver) {

    public ResolvePlaceCandidatesCommand(String requestId, String rawUrl, CancellationSignal cancellation,
            Duration requestBudget, StageObserver stageObserver, PlaceResolutionProgressObserver progressObserver) {
        this(requestId, rawUrl, cancellation, requestBudget, stageObserver, progressObserver, SourcePipelineObserver.NONE);
    }

	public ResolvePlaceCandidatesCommand(
			String requestId,
			String rawUrl,
			CancellationSignal cancellation) {
		this(requestId, rawUrl, cancellation, PlaceResolutionContract.OVERALL_DEADLINE, StageObserver.noOp());
	}

    public ResolvePlaceCandidatesCommand(String requestId, String rawUrl,
            CancellationSignal cancellation, Duration requestBudget) {
        this(requestId, rawUrl, cancellation, requestBudget, StageObserver.noOp());
    }

    public ResolvePlaceCandidatesCommand(String requestId, String rawUrl,
            CancellationSignal cancellation, Duration requestBudget, StageObserver stageObserver) {
        this(requestId, rawUrl, cancellation, requestBudget, stageObserver, PlaceResolutionProgressObserver.NONE);
    }

    public ResolvePlaceCandidatesCommand(String requestId, String rawUrl,
            CancellationSignal cancellation, Duration requestBudget, PlaceResolutionProgressObserver progressObserver) {
        this(requestId, rawUrl, cancellation, requestBudget, StageObserver.noOp(), progressObserver);
    }

	public ResolvePlaceCandidatesCommand {
		java.util.Objects.requireNonNull(progressObserver, "progressObserver");
        java.util.Objects.requireNonNull(pipelineObserver, "pipelineObserver");
		if (requestId == null
				|| !PlaceResolutionContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException(
					"requestId must be 1..64 printable ASCII characters");
		}
        if (stageObserver == null) throw new IllegalArgumentException("stageObserver must be present");
		if (cancellation == null) {
			throw new IllegalArgumentException("cancellation must be present");
		}
		if (requestBudget == null
				|| requestBudget.isNegative()
				|| requestBudget.compareTo(PlaceResolutionContract.OVERALL_DEADLINE) > 0) {
			throw new IllegalArgumentException(
					"requestBudget must be between zero and the approved overall deadline");
		}
	}

	@Override
	public String toString() {
		return "ResolvePlaceCandidatesCommand[requestId=" + this.requestId
				+ ", rawUrl=<redacted>, cancellation=<signal>, requestBudget="
				+ this.requestBudget + "]";
	}

    @FunctionalInterface
    public interface StageObserver {
        enum Stage { APIFY, GEMINI, KAKAO, CACHE_HIT, CACHE_MISS, CACHE_WRITE }
        void record(Stage stage, long elapsedNanos);
        static StageObserver noOp() { return (stage, elapsedNanos) -> { }; }
    }

	@FunctionalInterface
	public interface CancellationSignal {

		boolean isCancelled();
	}
}
