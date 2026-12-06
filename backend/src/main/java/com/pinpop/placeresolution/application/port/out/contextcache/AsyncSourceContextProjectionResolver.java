package com.pinpop.placeresolution.application.port.out.contextcache;

/** Private immutable-snapshot lookup used by the public async result projector. */
@FunctionalInterface
public interface AsyncSourceContextProjectionResolver {

	AsyncSourceContextProjectionResolution resolve(
			AsyncSourceContextProjectionQuery query, long remainingBudgetMillis);
}
