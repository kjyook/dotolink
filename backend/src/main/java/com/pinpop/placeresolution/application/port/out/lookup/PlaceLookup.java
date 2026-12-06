package com.pinpop.placeresolution.application.port.out.lookup;

import java.util.Objects;

/**
 * Provider-neutral outbound boundary for one bounded place lookup.
 *
 * <p>The caller supplies a fully assembled query. The adapter owns one provider exchange and
 * document mapping only; query composition, concurrency, region matching and selection remain
 * application/domain responsibilities.
 */
@FunctionalInterface
public interface PlaceLookup {

	PlaceLookupResult lookup(PlaceLookupCommand command);

	/**
	 * Linearizes one accepted call intent immediately before entering the provider adapter.
	 * Implementations keep their existing single-method contract; the application dispatcher owns
	 * the callback and releases its dequeue lock only after that callback succeeds.
	 */
	default PlaceLookupResult lookup(PlaceLookupCommand command, Runnable beforeDispatch) {
		Objects.requireNonNull(beforeDispatch, "beforeDispatch").run();
		return lookup(command);
	}
}
