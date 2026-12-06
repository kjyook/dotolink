package com.pinpop.placeresolution.application.port.out.contextcache;

/** Bounded immutable cache capability. Remaining budget is positive integer milliseconds. */
public interface SourceContextCache {

	SourceContextCacheResult find(
			SourceContextCacheKey key, String exactCaption, long remainingBudgetMillis);

	SourceContextCacheResult insertOrRead(
			SourceContextCacheWrite write, long remainingBudgetMillis);
}
