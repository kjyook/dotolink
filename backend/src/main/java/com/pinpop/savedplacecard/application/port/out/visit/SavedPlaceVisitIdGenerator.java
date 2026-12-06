package com.pinpop.savedplacecard.application.port.out.visit;

import java.util.UUID;

/** Supplies provisional IDs that remain unobservable when an attempt rolls back. */
@FunctionalInterface
public interface SavedPlaceVisitIdGenerator {

	UUID next(Kind kind);

	enum Kind {
		MUTATION_REQUEST,
		PLAN,
		VISIT_RECORD
	}

}
