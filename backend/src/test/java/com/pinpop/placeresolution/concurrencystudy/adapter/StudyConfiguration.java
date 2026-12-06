package com.pinpop.placeresolution.concurrencystudy.adapter;

/** Exact approved subject tuple bound independently from observed snapshot counters. */
public record StudyConfiguration(
		Topology topology,
		int requestConcurrency,
		int requestQueueCapacity,
		int apifyConcurrency,
		int geminiConcurrency,
		int kakaoConcurrency,
		KakaoFairness kakaoFairness) {

	public StudyConfiguration {
		if (topology == null || requestConcurrency <= 0 || requestQueueCapacity < 0
				|| apifyConcurrency <= 0 || geminiConcurrency <= 0 || kakaoConcurrency <= 0
				|| kakaoFairness == null) {
			throw new IllegalArgumentException("invalid study configuration");
		}
	}

	public enum Topology {
		CURRENT_GLOBAL_FAIL_FAST,
		GLOBAL_PIPELINE,
		PROVIDER_SCOPED
	}

	public enum KakaoFairness {
		CALL_FIFO,
		REQUEST_ROUND_ROBIN
	}
}
