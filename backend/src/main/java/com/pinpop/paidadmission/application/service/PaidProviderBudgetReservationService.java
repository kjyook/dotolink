package com.pinpop.paidadmission.application.service;

import java.util.Objects;

import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;

/** Maps the public operation contract to the internal provider-unit vector. */
public final class PaidProviderBudgetReservationService
		implements PaidProviderBudgetReservation {

	private static final PaidProviderBudget.Vector PREVIEW =
			new PaidProviderBudget.Vector(1, 1, 0);
	private static final PaidProviderBudget.Vector RESOLUTION =
			new PaidProviderBudget.Vector(1, 1, 10);

	private final PaidProviderBudget budget;

	public PaidProviderBudgetReservationService(PaidProviderBudget budget) {
		this.budget = Objects.requireNonNull(budget, "budget");
	}

    @Override public Reservation reserveEmbedding(int inputs) {
        if(inputs<1||inputs>20)throw new IllegalArgumentException("Embedding batch must be 1..20");
        var result=budget.reserve(new PaidProviderBudget.Vector(0,inputs,0));
        return new Reservation(result.accepted(),result.retryAfterSeconds());
    }

	@Override
	public Reservation reserve(PaidExtractionOperation operation) {
		Objects.requireNonNull(operation, "operation");
		PaidProviderBudget.Vector vector = switch (operation) {
			case PREVIEW -> PREVIEW;
            case RECOMMENDATION -> new PaidProviderBudget.Vector(0, 3, 0);
            case DAY_RECOMMENDATION -> new PaidProviderBudget.Vector(0, 4, 0);
            case DAY_RECOMMENDATION_SEARCH -> new PaidProviderBudget.Vector(0, 0, 0, 3, 0, 0);
            case NAVER_SOURCE -> new PaidProviderBudget.Vector(1, 2, 0, 30, 0, 10);
            case YOUTUBE_SOURCE -> new PaidProviderBudget.Vector(0, 1, 0, 10, 0, 0);
            case NAVER_MAP -> new PaidProviderBudget.Vector(0, 0, 0, 1, 1, 0);
            case NAVER_MANUAL -> new PaidProviderBudget.Vector(0, 0, 0, 1, 0, 0);
            case NAVER_ADDRESS_FOCUS -> new PaidProviderBudget.Vector(0, 0, 0, 0, 1, 0);
            case PET_INTERPRETATION -> new PaidProviderBudget.Vector(0, 1, 0);
			case MAP_PLACE_SEARCH -> new PaidProviderBudget.Vector(0, 0, 2);
			case MANUAL_PLACE_SEARCH -> new PaidProviderBudget.Vector(0, 0, 1);
			case RESOLUTION, ASYNC_WORKER -> RESOLUTION;
		};
		PaidProviderBudget.Reservation result = this.budget.reserve(vector);
		return new Reservation(result.accepted(), result.retryAfterSeconds());
	}
}
