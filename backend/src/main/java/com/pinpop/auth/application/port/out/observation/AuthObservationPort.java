package com.pinpop.auth.application.port.out.observation;

/** Adapter seam; emitters may only submit a tuple already validated by {@link AuthObservation}. */
@FunctionalInterface
public interface AuthObservationPort {

	void record(AuthObservation observation);

}
