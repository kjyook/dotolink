package com.pinpop.placeresolution.application.port.out.contextcache;

/** Resolves authenticated proof digests to one already-validated immutable snapshot. */
@FunctionalInterface
public interface SourceContextReferenceResolver {

	SourceContextReferenceResolution resolve(
			SourceContextReferenceQuery query, long remainingBudgetMillis);
}
