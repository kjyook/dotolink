package com.pinpop.modelinference.application.port.in;

/** Closed latency buckets; boundaries are 100ms, 1s, 5s and 15s. */
public enum ModelInvocationLatencyBucket {
	LT_100_MS,
	LT_1_S,
	LT_5_S,
	LT_15_S,
	GTE_15_S
}
