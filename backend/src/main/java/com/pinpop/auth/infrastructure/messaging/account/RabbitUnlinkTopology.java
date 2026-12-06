package com.pinpop.auth.infrastructure.messaging.account;

/** Exact, non-configurable PP-130 unlink topology names and routes. */
public final class RabbitUnlinkTopology {

	public static final String EXCHANGE = "pinpop.auth.unlink.v1";

	public static final String PRIMARY_QUEUE = "pinpop.auth.unlink.v1.primary";

	public static final String RETRY_1M_QUEUE = "pinpop.auth.unlink.v1.retry.1m";

	public static final String RETRY_5M_QUEUE = "pinpop.auth.unlink.v1.retry.5m";

	public static final String RETRY_30M_QUEUE = "pinpop.auth.unlink.v1.retry.30m";

	public static final String DLQ = "pinpop.auth.unlink.v1.dlq";

	public static final String PRIMARY = "unlink.primary";

	public static final String RETRY_1M = "unlink.retry.1m";

	public static final String RETRY_5M = "unlink.retry.5m";

	public static final String RETRY_30M = "unlink.retry.30m";

	public static final String DEAD = "unlink.dlq";

	private RabbitUnlinkTopology() {
	}
}
