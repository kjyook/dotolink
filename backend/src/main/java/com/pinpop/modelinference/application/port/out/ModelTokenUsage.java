package com.pinpop.modelinference.application.port.out;

/** Token counts reported by the provider; every count is optional but never negative. */
public record ModelTokenUsage(
		Long promptTokenCount,
		Long candidatesTokenCount,
		Long totalTokenCount,
		Long thoughtsTokenCount,
		Long cachedContentTokenCount) {

	public ModelTokenUsage {
		requireNonNegative(promptTokenCount, "promptTokenCount");
		requireNonNegative(candidatesTokenCount, "candidatesTokenCount");
		requireNonNegative(totalTokenCount, "totalTokenCount");
		requireNonNegative(thoughtsTokenCount, "thoughtsTokenCount");
		requireNonNegative(cachedContentTokenCount, "cachedContentTokenCount");
	}

	public ModelTokenUsage(Long prompt, Long candidates, Long total, Long thoughts) {
		this(prompt, candidates, total, thoughts, null);
	}

	public static ModelTokenUsage absent() {
		return new ModelTokenUsage(null, null, null, null);
	}

	private static void requireNonNegative(Long value, String field) {
		if (value != null && value < 0) {
			throw new IllegalArgumentException(field + " must be non-negative");
		}
	}
}
