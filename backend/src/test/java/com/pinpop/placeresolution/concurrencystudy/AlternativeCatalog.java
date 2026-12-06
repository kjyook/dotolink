package com.pinpop.placeresolution.concurrencystudy;

import java.util.List;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

final class AlternativeCatalog {

	static final List<Entry> ENTRIES = List.of(
			new Entry(
					"alt-unbounded-queue",
					"SAFETY_REJECTED",
					"UNBOUNDED_QUEUE_VIOLATES_FINITE_Q_AND_TASK_BOUND",
					"EXCLUDE_FROM_PP154_AND_FORBID_IN_PP155_WITHOUT_SUPERSEDING_APPROVAL",
					List.of("SUPERSEDING_APPROVAL_REPLACES_BOUNDED_RESOURCE_SAFETY_CONTRACT"),
					"PP155_PROVIDER_CONCURRENCY_SAFETY"),
			new Entry(
					"alt-pre-admission-eager-task-submission",
					"SAFETY_REJECTED",
					"PRE_ADMISSION_TASK_CREATION_VIOLATES_ADMISSION_AND_TASK_BOUNDS",
					"EXCLUDE_FROM_PP154_AND_FORBID_IN_PP155_WITHOUT_SUPERSEDING_APPROVAL",
					List.of("SUPERSEDING_APPROVAL_REPLACES_BOUNDED_RESOURCE_SAFETY_CONTRACT"),
					"PP155_PROVIDER_CONCURRENCY_SAFETY"),
			new Entry(
					"alt-nested-provider-permit-wait",
					"SAFETY_REJECTED",
					"NESTED_PROVIDER_PERMIT_WAIT_VIOLATES_NO_HOLD_AND_WAIT",
					"EXCLUDE_FROM_PP154_AND_FORBID_IN_PP155_WITHOUT_SUPERSEDING_APPROVAL",
					List.of("SUPERSEDING_CONCURRENCY_SPEC_PROVES_DEADLOCK_FREE_RESOURCE_ORDER_AND_FINITE_BOUNDS"),
					"PP155_PROVIDER_CONCURRENCY_SAFETY"),
			new Entry(
					"alt-post-deadline-or-cancel-dispatch",
					"SAFETY_REJECTED",
					"DISPATCH_REQUIRES_POSITIVE_BUDGET_AND_NON_CANCELLED_REQUEST",
					"EXCLUDE_FROM_PP154_AND_FORBID_IN_PP155_WITHOUT_SUPERSEDING_APPROVAL",
					List.of("SUPERSEDING_API_AND_PROVIDER_COST_CONTRACT_CHANGES_DEADLINE_OR_CANCELLATION_SEMANTICS"),
					"PP155_PROVIDER_CONCURRENCY_SAFETY"),
			new Entry(
					"alt-route-aware-weighted-or-reserved-admission",
					"DEFERRED",
					"ROUTE_POLICY_AND_MIXED_ROUTE_EVIDENCE_NOT_APPROVED",
					"EXCLUDE_FROM_PP154_GRID_AND_DEFER_TO_FUTURE_SPEC",
					List.of(
							"MIXED_ROUTE_HOL_OR_STARVATION_EVIDENCE",
							"PRODUCT_ROUTE_PRIORITY_WEIGHT_AND_RESERVATION_POLICY_APPROVED",
							"PP155_MATERIAL_REPLAN_APPROVED"),
					"PRODUCT_POLICY_AND_PP155_REPLAN"),
			new Entry(
					"alt-adaptive-concurrency",
					"DEFERRED",
					"LIVE_FEEDBACK_SLO_AND_CONTROL_STABILITY_NOT_APPROVED",
					"EXCLUDE_FROM_PP154_GRID_AND_DEFER_TO_FUTURE_SPEC",
					List.of(
							"LIVE_CONCURRENCY_FEEDBACK_METRIC_AVAILABLE",
							"PRODUCTION_SLO_AND_CONTROL_BOUNDS_APPROVED",
							"FAILSAFE_ROLLBACK_AND_HIGH_RISK_ROLLOUT_APPROVED"),
					"FOLLOWUP_HIGH_RISK_RUNTIME_CONCURRENCY_SPEC"),
			new Entry(
					"alt-token-bucket-rate-limiting",
					"DEFERRED",
					"RATE_LIMITING_REQUIRES_PROVIDER_QPS_BURST_AND_QUOTA_CONTRACT",
					"EXCLUDE_FROM_PP154_GRID_AND_DEFER_TO_FUTURE_SPEC",
					List.of(
							"PROVIDER_QPS_BURST_REFILL_AND_QUOTA_APPROVED",
							"TOKEN_BUCKET_CLOCK_AND_PROCESS_OR_REPLICA_SCOPE_APPROVED"),
					"FOLLOWUP_PROVIDER_RATE_LIMIT_SPEC"),
			new Entry(
					"alt-circuit-breaker-or-retry-budget",
					"DEFERRED",
					"FAILURE_ISOLATION_RETRY_COST_AND_IDEMPOTENCY_POLICY_NOT_APPROVED",
					"EXCLUDE_FROM_PP154_GRID_AND_DEFER_TO_FUTURE_SPEC",
					List.of(
							"FAILURE_CLASSIFICATION_BREAKER_WINDOW_AND_STATE_POLICY_APPROVED",
							"RETRYABLE_FAILURE_BACKOFF_IDEMPOTENCY_AND_COST_BUDGET_APPROVED"),
					"FOLLOWUP_PROVIDER_RESILIENCE_SPEC"),
			new Entry(
					"alt-distributed-cross-replica-governor",
					"DEFERRED",
					"STUDY_IS_PROCESS_LOCAL_AND_HAS_NO_MULTI_REPLICA_COORDINATION_CONTRACT",
					"EXCLUDE_FROM_PP154_GRID_AND_DEFER_TO_FUTURE_SPEC",
					List.of(
							"MULTI_REPLICA_DEPLOYMENT_AND_CROSS_REPLICA_CAPACITY_REQUIRED",
							"COORDINATION_CONSISTENCY_PARTITION_LEASE_AND_ROLLBACK_APPROVED"),
					"FOLLOWUP_INFRA_HIGH_RISK_DISTRIBUTED_GOVERNOR_SPEC"),
			new Entry(
					"alt-async-worker-queue-orchestration",
					"DEFERRED",
					"SYNCHRONOUS_API_EXCLUDES_DURABLE_JOB_AND_BUSINESS_QUEUE",
					"EXCLUDE_FROM_PP154_GRID_AND_DEFER_TO_FUTURE_SPEC",
					List.of(
							"ASYNC_202_JOB_STATUS_AND_POLLING_CONTRACT_APPROVED",
							"BUSINESS_QUEUE_MESSAGE_ACK_RETRY_DLQ_IDEMPOTENCY_AND_PERSISTENCE_APPROVED"),
					"FOLLOWUP_ASYNC_ORCHESTRATION_HIGH_RISK_SPEC"));

	private AlternativeCatalog() {
	}

	static ArrayNode toJson(ObjectMapper mapper) {
		ArrayNode array = mapper.createArrayNode();
		for (Entry entry : ENTRIES) {
			ObjectNode node = array.addObject();
			node.put("id", entry.id());
			node.put("disposition", entry.disposition());
			node.put("reasonCode", entry.reasonCode());
			node.put("scopeDecision", entry.scopeDecision());
			ArrayNode triggers = node.putArray("reconsiderationTriggers");
			entry.reconsiderationTriggers().forEach(triggers::add);
			node.put("ownerBoundary", entry.ownerBoundary());
		}
		return array;
	}

	static void validate(JsonNode node) {
		if (!node.isArray() || node.size() != ENTRIES.size()) {
			throw new IllegalStateException("alternative catalog count drift");
		}
		Set<String> candidateIds = StudyProtocol.candidates().stream()
				.map(StudyProtocol.Candidate::id).collect(java.util.stream.Collectors.toSet());
		for (int index = 0; index < ENTRIES.size(); index++) {
			Entry expected = ENTRIES.get(index);
			JsonNode actual = node.get(index);
			List<String> fields = new java.util.ArrayList<>();
			fields.addAll(actual.propertyNames());
			if (!fields.equals(List.of(
					"id", "disposition", "reasonCode", "scopeDecision",
					"reconsiderationTriggers", "ownerBoundary"))
					|| !expected.id().equals(actual.path("id").asText())
					|| !expected.disposition().equals(actual.path("disposition").asText())
					|| !expected.reasonCode().equals(actual.path("reasonCode").asText())
					|| !expected.scopeDecision().equals(actual.path("scopeDecision").asText())
					|| !expected.ownerBoundary().equals(actual.path("ownerBoundary").asText())
					|| candidateIds.contains(expected.id())
					|| !expected.id().startsWith("alt-")) {
				throw new IllegalStateException("alternative catalog entry drift at " + index);
			}
			List<String> triggers = new java.util.ArrayList<>();
			actual.path("reconsiderationTriggers")
					.forEach(value -> triggers.add(value.asText()));
			if (!triggers.equals(expected.reconsiderationTriggers()) || triggers.isEmpty()) {
				throw new IllegalStateException("alternative trigger order drift at " + index);
			}
		}
	}

	record Entry(
			String id,
			String disposition,
			String reasonCode,
			String scopeDecision,
			List<String> reconsiderationTriggers,
			String ownerBoundary) {
	}
}
