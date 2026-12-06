package com.pinpop.extractionjob.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

/** One lock namespace shared by mutation, retention and APNs invalidation. */
final class NativeExtractionCoordinationLocks {
	private NativeExtractionCoordinationLocks() { }
	static void device(JdbcClient jdbc) { lock(jdbc, 0x44455643); }
	static void grant(JdbcClient jdbc) { lock(jdbc, 0x47524e54); }
	private static void lock(JdbcClient jdbc, int purpose) {
		jdbc.sql("select pg_advisory_xact_lock(:first, :second)")
				.param("first", 0x50494e50).param("second", purpose)
				.query((row, number) -> Boolean.TRUE).single();
	}
}
