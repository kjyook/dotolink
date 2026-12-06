package com.pinpop.auth.infrastructure.observability;

/** Aggregate DB projection; implementations must never return row identifiers or key IDs. */
@FunctionalInterface
public interface AuthOperationsSnapshotReader {

	AuthOperationsSnapshot read();
}
