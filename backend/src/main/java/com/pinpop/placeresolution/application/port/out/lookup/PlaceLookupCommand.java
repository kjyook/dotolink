package com.pinpop.placeresolution.application.port.out.lookup;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

/** One lookup attempt over a complete, application-composed query. */
public record PlaceLookupCommand(
		String query,
		Duration remainingRequestBudget,
		CancellationSignal cancellation,
		long decisionDeadlineNanos,
		LongSupplier nanoTime, Kind kind) {

    public enum Kind { KEYWORD, MAP_KEYWORD, ADDRESS, MAP_ADDRESS }
    public int maximumQueryBytes() { return (kind == Kind.ADDRESS || kind == Kind.MAP_ADDRESS) ? 1024 : PlaceLookupContract.MAX_QUERY_BYTES; }
    public PlaceLookupCommand(String query, Duration budget, CancellationSignal cancellation,
            long deadline, LongSupplier nanoTime) {
        this(query, budget, cancellation, deadline, nanoTime, Kind.KEYWORD);
    }
	public static final long RELATIVE_BUDGET = Long.MIN_VALUE;
	public static final Duration CALL_DEADLINE = Duration.ofSeconds(4);
	public static final Duration TERMINALIZATION_RESERVE = Duration.ofSeconds(1);

	public PlaceLookupCommand(
			String query,
			Duration remainingRequestBudget,
			CancellationSignal cancellation) {
		this(query, remainingRequestBudget, cancellation, RELATIVE_BUDGET, System::nanoTime, Kind.KEYWORD);
	}

	public PlaceLookupCommand {
        Objects.requireNonNull(kind, "kind");
		PlaceLookupContract.requireWellFormedUnicode(query, "query");
		if (query.isBlank()) {
			throw new IllegalArgumentException("query must be nonblank");
		}
		Objects.requireNonNull(remainingRequestBudget, "remainingRequestBudget");
		Objects.requireNonNull(cancellation, "cancellation");
		Objects.requireNonNull(nanoTime, "nanoTime");
		if (remainingRequestBudget.isZero() || remainingRequestBudget.isNegative()) {
			throw new IllegalArgumentException("remainingRequestBudget must be positive");
		}
	}

	public boolean hasDecisionDeadline() {
		return this.decisionDeadlineNanos != RELATIVE_BUDGET;
	}

	/** The raw query is private provider input and must never appear in a log message. */
	@Override
	public String toString() {
		return "PlaceLookupCommand[query=<redacted "
				+ PlaceLookupContract.utf8Length(this.query) + " bytes>"
				+ ", remainingRequestBudget=" + this.remainingRequestBudget
				+ ", deadlineMode=" + (hasDecisionDeadline() ? "ABSOLUTE" : "RELATIVE") + "]";
	}
}
