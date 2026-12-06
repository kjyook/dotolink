package com.pinpop.placeresolution.application.port.in;

/** V2-only runtime readiness; the disabled implementation must not touch JDBC. */
@FunctionalInterface
public interface CheckSourceContextCacheReadinessUseCase {

	boolean ready();
}
