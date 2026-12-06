package com.pinpop.extraction.infrastructure.apify;

import java.math.BigDecimal;

import com.pinpop.extraction.infrastructure.observability.ProviderObservation.PricingCategory;
import com.pinpop.extraction.infrastructure.apify.ApifyJson.ShapeGuard;
import tools.jackson.databind.JsonNode;

/**
 * Everything this adapter is allowed to remember about one Actor run: lifecycle status, the facts
 * the approved invariants are checked against, and the storage identifiers cleanup must delete.
 *
 * <p>The snapshot is request-scoped and memory-only. Identifiers never leave it.
 */
record RunSnapshot(
		String id,
		String status,
		String buildNumber,
		BigDecimal maxTotalChargeUsd,
		Integer restartCount,
		Integer rebootCount,
		Integer resurrectCount,
		String defaultDatasetId,
		String defaultKeyValueStoreId,
		String defaultRequestQueueId,
		PricingCategory pricingCategory,
		boolean requiredStorageIdsValidInSnapshot,
		boolean shapeValid,
		BigDecimal usageTotalUsd) {

	/**
	 * Parses a run payload tolerantly. A defect marks the snapshot as shape-invalid rather than
	 * aborting, because a run whose response is partly unusable still has to be cleaned up.
	 *
	 * <p>Facts are adopted only from a payload that positively identifies itself as
	 * {@code expectedId}. A response carrying another run's id, a malformed id, or no id at all
	 * cannot be attributed to this run, so none of its facts may be believed: its terminal status
	 * would otherwise confirm a run that never finished, and its storage identifiers would become
	 * deletion targets belonging to somebody else. Such a response yields a snapshot that asserts
	 * nothing, leaving the caller with whatever it already knew.
	 *
	 * @param expectedId the identifier this snapshot must describe. It is read once from the create
	 * response, validated, and then frozen for the request, so no later response can redefine which
	 * run this adapter is responsible for.
	 */
	static RunSnapshot parse(JsonNode data, String expectedId) {
		ShapeGuard guard = new ShapeGuard();
		guard.require(data.isObject());

		if (!expectedId.equals(ApifyJson.tolerantText(data, "id", guard))) {
			return unattributed(expectedId);
		}

		JsonNode options = ApifyJson.tolerantObject(data, "options", guard);
		JsonNode stats = ApifyJson.tolerantObject(data, "stats", guard);

		String defaultDatasetId = ApifyJson.tolerantText(data, "defaultDatasetId", guard);
		String defaultKeyValueStoreId =
				ApifyJson.tolerantText(data, "defaultKeyValueStoreId", guard);
		String defaultRequestQueueId = ApifyJson.tolerantText(data, "defaultRequestQueueId", guard);

		return new RunSnapshot(
				expectedId,
				ApifyJson.tolerantText(data, "status", guard),
				ApifyJson.tolerantText(data, "buildNumber", guard),
				ApifyJson.tolerantDecimal(options, "maxTotalChargeUsd", guard),
				ApifyJson.tolerantNonNegativeInteger(stats, "restartCount", guard),
				ApifyJson.tolerantNonNegativeInteger(stats, "rebootCount", guard),
				ApifyJson.tolerantNonNegativeInteger(stats, "resurrectCount", guard),
				defaultDatasetId,
				defaultKeyValueStoreId,
				defaultRequestQueueId,
				pricingCategory(data),
				ApifyProtocol.isValidProviderId(defaultDatasetId)
						&& ApifyProtocol.isValidProviderId(defaultKeyValueStoreId)
						&& ApifyProtocol.isValidProviderId(defaultRequestQueueId),
				guard.isValid(), null);
	}

	/**
	 * A snapshot that asserts nothing about the run: no status, so it can never be read as
	 * terminal, and no identifiers, so it can never contribute a deletion target.
	 */
	private static RunSnapshot unattributed(String expectedId) {
		return new RunSnapshot(
				expectedId, null, null, null, null, null, null, null, null, null,
				PricingCategory.UNAVAILABLE, false, false, null);
	}

	/**
	 * Carries forward storage identifiers and pricing facts this newer snapshot dropped.
	 *
	 * <p>A retained identifier is a best-effort deletion target only: it does not make the newer
	 * snapshot's own identifiers valid, so a run whose terminal response omits them still fails
	 * cleanup.
	 */
	RunSnapshot withIdentifiersRetainedFrom(RunSnapshot previous) {
		return new RunSnapshot(
				this.id,
				this.status,
				this.buildNumber,
				this.maxTotalChargeUsd,
				this.restartCount,
				this.rebootCount,
				this.resurrectCount,
				deletionTarget(this.defaultDatasetId, previous.defaultDatasetId),
				deletionTarget(this.defaultKeyValueStoreId, previous.defaultKeyValueStoreId),
				deletionTarget(this.defaultRequestQueueId, previous.defaultRequestQueueId),
				this.pricingCategory == PricingCategory.UNAVAILABLE
						? previous.pricingCategory
						: this.pricingCategory,
				this.requiredStorageIdsValidInSnapshot,
				this.shapeValid, this.usageTotalUsd);
	}

	boolean conflictsWithStorageIdsOf(RunSnapshot previous) {
		return conflictsWithStorageId(this.defaultDatasetId, previous.defaultDatasetId)
				|| conflictsWithStorageId(this.defaultKeyValueStoreId, previous.defaultKeyValueStoreId)
				|| conflictsWithStorageId(this.defaultRequestQueueId, previous.defaultRequestQueueId);
	}

	private static boolean conflictsWithStorageId(String observed, String bound) {
		return observed != null && ApifyProtocol.isValidProviderId(bound) && !bound.equals(observed);
	}

	boolean isTerminal() {
		return this.status != null && ApifyProtocol.TERMINAL_RUN_STATUSES.contains(this.status);
	}

	boolean hasKnownStatus() {
		return this.status != null && ApifyProtocol.KNOWN_RUN_STATUSES.contains(this.status);
	}

	boolean hasCompleteRestartStats() {
		return this.restartCount != null && this.rebootCount != null && this.resurrectCount != null;
	}

	boolean hasNonzeroRuntimeRestart() {
		return (this.restartCount != null && this.restartCount != 0)
				|| (this.rebootCount != null && this.rebootCount != 0)
				|| (this.resurrectCount != null && this.resurrectCount != 0);
	}

	/**
	 * Redacts the run and storage identifiers. They are legitimate outbound path components but
	 * never legitimate output, and this record is reachable from several types, so the generated
	 * record {@code toString()} would be one accidental interpolation away from disclosing them.
	 */
	@Override
	public String toString() {
		return "RunSnapshot[id=<redacted>, status=" + this.status
				+ ", buildNumber=" + this.buildNumber
				+ ", maxTotalChargeUsd=" + this.maxTotalChargeUsd
				+ ", restartCount=" + this.restartCount
				+ ", rebootCount=" + this.rebootCount
				+ ", resurrectCount=" + this.resurrectCount
				+ ", storageIds=<redacted>"
				+ ", pricingCategory=" + this.pricingCategory
				+ ", requiredStorageIdsValidInSnapshot=" + this.requiredStorageIdsValidInSnapshot
				+ ", shapeValid=" + this.shapeValid + "]";
	}

	/** Keep monetary parsing separate from the existing tolerant business mapper. */
    static RunSnapshot parse(JsonNode data, String expectedId, byte[] body) {
        RunSnapshot facts = parse(data, expectedId);
        BigDecimal usd = null;
        try {
            var mapper = tools.jackson.databind.json.JsonMapper.builder(
                    tools.jackson.core.json.JsonFactory.builder()
                        .enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
                .enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
            JsonNode root;
            try (var parser = mapper.createParser(body)) { root = mapper.readTree(parser); if (parser.nextToken() != null) return facts; }
            JsonNode raw = root == null ? null : root.get("data");
            JsonNode rawId = raw == null ? null : raw.get("id");
            if (rawId != null && rawId.isString() && expectedId.equals(rawId.stringValue())) {
                JsonNode value = raw.get("usageTotalUsd");
                if (value != null && value.isNumber()) {
                    BigDecimal candidate = value.decimalValue();
                    double number = candidate.doubleValue();
                    if (candidate.signum() >= 0 && Double.isFinite(number) && (candidate.signum() == 0 || number > 0)) usd = candidate;
                }
            }
        } catch (RuntimeException ignored) { /* Unknown observation, unchanged business shape. */ }
        return new RunSnapshot(facts.id, facts.status, facts.buildNumber, facts.maxTotalChargeUsd,
            facts.restartCount, facts.rebootCount, facts.resurrectCount, facts.defaultDatasetId,
            facts.defaultKeyValueStoreId, facts.defaultRequestQueueId, facts.pricingCategory,
            facts.requiredStorageIdsValidInSnapshot, facts.shapeValid, usd);
    }

	private static String deletionTarget(String current, String previous) {
		if (ApifyProtocol.isValidProviderId(current)) {
			return current;
		}
		return ApifyProtocol.isValidProviderId(previous) ? previous : current;
	}

	private static PricingCategory pricingCategory(JsonNode data) {
		JsonNode pricingInfo = data.get("pricingInfo");
		if (pricingInfo == null || pricingInfo.isNull()) {
			return PricingCategory.UNAVAILABLE;
		}
		if (!pricingInfo.isObject()) {
			return PricingCategory.UNKNOWN;
		}
		JsonNode pricingModel = pricingInfo.get("pricingModel");
		if (pricingModel == null || !pricingModel.isString()) {
			return PricingCategory.UNKNOWN;
		}
		return switch (pricingModel.stringValue()) {
			case "PAY_PER_EVENT" -> PricingCategory.PAY_PER_EVENT;
			case "PRICE_PER_DATASET_ITEM" -> PricingCategory.PRICE_PER_DATASET_ITEM;
			case "FLAT_PRICE_PER_MONTH" -> PricingCategory.FLAT_PRICE_PER_MONTH;
			case "FREE" -> PricingCategory.FREE;
			default -> PricingCategory.UNKNOWN;
		};
	}
}
