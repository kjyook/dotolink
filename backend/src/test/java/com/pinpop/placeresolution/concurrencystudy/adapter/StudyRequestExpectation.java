package com.pinpop.placeresolution.concurrencystudy.adapter;

/** Expected sanitized stage/call terminal script for one protocol request. */
public record StudyRequestExpectation(
		int requestOrdinal,
		long offerAtMillis,
		long deadlineAtMillis,
		long terminalSignalAtMillis,
		int apifyCallCount,
		int geminiCallCount,
		int kakaoCallCount,
		boolean cleanupRequired,
		TerminalExpectation terminalExpectation) {

	public StudyRequestExpectation {
		if (requestOrdinal < 0 || offerAtMillis < 0
				|| deadlineAtMillis <= offerAtMillis
				|| terminalSignalAtMillis < offerAtMillis
				|| terminalSignalAtMillis > deadlineAtMillis
				|| apifyCallCount < 0 || apifyCallCount > 1
				|| geminiCallCount < 0 || geminiCallCount > 1
				|| kakaoCallCount < 0 || kakaoCallCount > 10
				|| terminalExpectation == null
				|| (cleanupRequired && apifyCallCount == 0)) {
			throw new IllegalArgumentException("invalid request expectation");
		}
		if (terminalExpectation == TerminalExpectation.DEADLINE
				&& terminalSignalAtMillis != deadlineAtMillis) {
			throw new IllegalArgumentException("deadline terminal signal must equal deadline");
		}
		if (terminalExpectation == TerminalExpectation.CANCELLED
				&& terminalSignalAtMillis >= deadlineAtMillis) {
			throw new IllegalArgumentException("cancellation must precede deadline");
		}
	}

	public enum TerminalExpectation {
		SUCCESS_OR_PARTIAL,
		CANCELLED,
		DEADLINE
	}
}
