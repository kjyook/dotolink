package com.pinpop.placeresolution.concurrencystudy;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Closed aggregate reducer, applicability and null contract in metric dictionary order. */
final class StudyMetricContract {

	static final List<Entry> ENTRIES = List.of(
			entry("offered", "SUM", "ALL", "NEVER"),
			entry("admitted", "SUM", "ALL", "NEVER"),
			entry("queueRejected", "SUM", "ALL", "NEVER"),
			entry("cancelled", "SUM", "ALL", "NEVER"),
			entry("deadlineBeforeDispatch", "SUM", "ALL", "NEVER"),
			entry("onTimeCompleted", "SUM", "ALL", "NEVER"),
			entry("terminalCompleted", "SUM", "ALL", "NEVER"),
			entry("onTimeRateMicros", "MIN", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("onTimeThroughputMicros", "EQUAL_WEIGHT_MEAN", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("terminalThroughputMicros", "EQUAL_WEIGHT_MEAN", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("totalLatencyP50Millis", "NEAREST_RANK_P50", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("totalLatencyP95Millis", "EQUAL_WEIGHT_MEAN", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("completedTotalWaitP50Millis", "NEAREST_RANK_P50", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("completedTotalWaitP95Millis", "EQUAL_WEIGHT_MEAN", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("admissionWaitP50Millis", "NEAREST_RANK_P50", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("admissionWaitP95Millis", "NEAREST_RANK_P95", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("apifyWaitP50Millis", "NEAREST_RANK_P50", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("apifyWaitP95Millis", "NEAREST_RANK_P95", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("geminiWaitP50Millis", "NEAREST_RANK_P50", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("geminiWaitP95Millis", "NEAREST_RANK_P95", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("kakaoWaitP50Millis", "NEAREST_RANK_P50", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("kakaoWaitP95Millis", "NEAREST_RANK_P95", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("queueDepthP50", "NEAREST_RANK_P50", "ALL", "EMPTY_SAMPLE"),
			entry("queueDepthP95", "NEAREST_RANK_P95", "ALL", "EMPTY_SAMPLE"),
			entry("queueDepthMax", "MAX", "ALL", "NEVER"),
			entry("queueAgeMaxMillis", "MAX", "ALL", "NEVER"),
			entry("maxAdmitted", "MAX", "ALL", "NEVER"),
			entry("maxApifyInFlight", "MAX", "ALL", "NEVER"),
			entry("maxGeminiInFlight", "MAX", "ALL", "NEVER"),
			entry("maxKakaoInFlight", "MAX", "ALL", "NEVER"),
			entry("maxProviderWaiter", "MAX", "ALL", "NEVER"),
			entry("maxKakaoRequestBuckets", "MAX", "ALL", "NEVER"),
			entry("maxLogicalLookups", "MAX", "ALL", "NEVER"),
			entry("maxRunnableTasks", "MAX", "ALL", "NEVER"),
			entry("maxLiveTasks", "MAX", "ALL", "NEVER"),
			entry("apifySaturationMicros", "EQUAL_WEIGHT_MEAN", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("geminiSaturationMicros", "EQUAL_WEIGHT_MEAN", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("kakaoSaturationMicros", "EQUAL_WEIGHT_MEAN", "PERFORMANCE", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("jainFairnessMicros", "MIN", "FAIRNESS", "INAPPLICABLE_OR_EMPTY_SAMPLE"),
			entry("starvationCount", "MAX", "ALL", "NEVER"),
			entry("permitCapViolationCount", "MAX", "ALL", "NEVER"),
			entry("queueTaskBoundViolationCount", "MAX", "ALL", "NEVER"),
			entry("postTerminalDispatchCount", "MAX", "ALL", "NEVER"),
			entry("cleanupMissedCount", "MAX", "ALL", "NEVER"),
			entry("leakCount", "MAX", "ALL", "NEVER"),
			entry("orderingViolationCount", "MAX", "ALL", "NEVER"),
			entry("callCapOrStageOrderViolationCount", "MAX", "ALL", "NEVER"),
			entry("eagerSubmissionViolationCount", "MAX", "ALL", "NEVER"),
			entry("safetyViolationCount", "MAX", "ALL", "NEVER"),
			entry("apifyCallCount", "SUM", "ALL", "NEVER"),
			entry("geminiCallCount", "SUM", "ALL", "NEVER"),
			entry("kakaoCallCount", "SUM", "ALL", "NEVER"),
			entry("maxApifyCallsPerRequest", "MAX", "ALL", "NEVER"),
			entry("maxGeminiCallsPerRequest", "MAX", "ALL", "NEVER"),
			entry("maxKakaoCallsPerRequest", "MAX", "ALL", "NEVER"));

	private StudyMetricContract() {
	}

	static List<String> ids() {
		return ENTRIES.stream().map(Entry::id).toList();
	}

	static ArrayNode toJson(ObjectMapper mapper) {
		ArrayNode array = mapper.createArrayNode();
		for (Entry entry : ENTRIES) {
			ObjectNode node = array.addObject();
			node.put("id", entry.id());
			node.put("reducer", entry.reducer());
			node.put("applicability", entry.applicability());
			node.put("nullRule", entry.nullRule());
		}
		return array;
	}

	static void validate(JsonNode node) {
		if (!node.isArray() || node.size() != ENTRIES.size()) {
			throw new IllegalStateException("metric contract cardinality drift");
		}
		for (int index = 0; index < ENTRIES.size(); index++) {
			Entry expected = ENTRIES.get(index);
			JsonNode actual = node.get(index);
			if (!new ArrayList<>(actual.propertyNames()).equals(List.of(
					"id", "reducer", "applicability", "nullRule"))
					|| !expected.id().equals(actual.path("id").asText())
					|| !expected.reducer().equals(actual.path("reducer").asText())
					|| !expected.applicability().equals(actual.path("applicability").asText())
					|| !expected.nullRule().equals(actual.path("nullRule").asText())) {
				throw new IllegalStateException("metric contract drift at " + index);
			}
		}
	}

	private static Entry entry(
			String id, String reducer, String applicability, String nullRule) {
		return new Entry(id, reducer, applicability, nullRule);
	}

	record Entry(String id, String reducer, String applicability, String nullRule) {
	}
}
