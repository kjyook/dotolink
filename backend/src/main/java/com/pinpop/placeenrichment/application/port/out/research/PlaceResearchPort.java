package com.pinpop.placeenrichment.application.port.out.research;

/** Provider-neutral outbound capability for one bounded place-research attempt. */
@FunctionalInterface
public interface PlaceResearchPort {

	PlaceResearchTypes.Result research(PlaceResearchTypes.Request request);

	default PlaceResearchTypes.Result research(
			PlaceResearchTypes.Request request,
			PlaceResearchTypes.ExecutionContext execution,
			long budgetMillis) {
		if (execution == null || budgetMillis < 0 || budgetMillis > 180_000) {
			throw new IllegalArgumentException("invalid place research execution");
		}
		return research(request);
	}
}
