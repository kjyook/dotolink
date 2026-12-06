package com.pinpop.placeresolution.application.port.out.context;

/**
 * Application port for the single structured collection-context provider call.
 *
 * <p>Nothing here names a provider. The adapter behind it runs at most one inference and returns
 * a typed result for every business and provider failure, so only a programmer invariant
 * violation throws.
 */
@FunctionalInterface
public interface CollectionContextExtraction {

	/**
	 * Opaque, adapter-owned immutable state captured by the request's readiness preflight. The
	 * application carries it from preflight to call without being able to read or forge it, which
	 * is what keeps a flag or credential change mid-request from altering an approved snapshot.
	 */
	interface Context {
	}

	CollectionContextExtractionResult extract(CollectionContextExtractionCommand command);
}
