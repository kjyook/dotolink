package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;

/** Exact-USD lane separation. Pricing and provider usage acquisition remain W2 responsibilities. */
public final class EvaluationCostLedger {
	public static final String VERSION = "usd-cost-lanes.v1";

	private static final EnumSet<CostLane> CANDIDATE = EnumSet.of(CostLane.A, CostLane.B, CostLane.C);
	private static final EnumSet<CostLane> EVALUATION = EnumSet.of(
			CostLane.COMMON, CostLane.JUDGE_EVIDENCE, CostLane.JUDGE);

	public Summary summarize(CostSnapshot snapshot) {
		return new Summary(snapshot, sum(snapshot, CANDIDATE),
				sum(snapshot, EVALUATION), sum(snapshot, EnumSet.allOf(CostLane.class)));
	}

	private static Optional<BigDecimal> sum(CostSnapshot snapshot, EnumSet<CostLane> lanes) {
		BigDecimal result = BigDecimal.ZERO;
		for (CostLane lane : lanes) {
			Optional<BigDecimal> value = snapshot.usdByLane().get(lane);
			if (value == null || value.isEmpty()) {
				return Optional.empty();
			}
			result = result.add(value.get());
		}
		return Optional.of(result.stripTrailingZeros());
	}

	public static CostSnapshot snapshot(Map<CostLane, BigDecimal> known) {
		Map<CostLane, Optional<BigDecimal>> values = new EnumMap<>(CostLane.class);
		for (CostLane lane : CostLane.values()) {
			values.put(lane, Optional.ofNullable(known.get(lane)));
		}
		return new CostSnapshot(values);
	}

	public record Summary(CostSnapshot lanes, Optional<BigDecimal> candidateGenerationUsd,
			Optional<BigDecimal> evaluationOverheadUsd, Optional<BigDecimal> allIncurredUsd) {
		public Summary {
			java.util.Objects.requireNonNull(lanes, "lanes");
			java.util.Objects.requireNonNull(candidateGenerationUsd, "candidateGenerationUsd");
			java.util.Objects.requireNonNull(evaluationOverheadUsd, "evaluationOverheadUsd");
			java.util.Objects.requireNonNull(allIncurredUsd, "allIncurredUsd");
		}
	}
}
