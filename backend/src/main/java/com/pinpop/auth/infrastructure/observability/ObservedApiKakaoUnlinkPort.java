package com.pinpop.auth.infrastructure.observability;

import java.time.Duration;

import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;

/** Day-0 provider observation; channel comes only from the authenticated session. */
public final class ObservedApiKakaoUnlinkPort implements KakaoUnlinkPort {

	private final KakaoUnlinkPort delegate;

	private final WithdrawalObservationContext context;

	private final SafeAuthObservationRecorder observations;

	public ObservedApiKakaoUnlinkPort(KakaoUnlinkPort delegate,
			WithdrawalObservationContext context, AuthObservationPort observations) {
		this.delegate = delegate;
		this.context = context;
		this.observations = new SafeAuthObservationRecorder(observations);
	}

	@Override
	public Result unlink(CanonicalKakaoSubject subject, Duration timeout) {
		long started = System.nanoTime();
		Result result = this.delegate.unlink(subject, timeout);
		WithdrawalObservationContext.Entry entry = this.context.current();
		if (entry != null) {
			entry.markProviderObserved();
			this.observations.record(entry.channel(), Stage.WITHDRAWAL,
					result == Result.COMPLETED ? Outcome.SUCCESS : Outcome.RETRYABLE_FAILURE,
					switch (result) {
						case COMPLETED -> Reason.NONE;
						case PROVIDER_UNAVAILABLE -> Reason.PROVIDER_UNAVAILABLE;
						case PROVIDER_UNEXPECTED -> Reason.UNEXPECTED;
					}, started);
		}
		return result;
	}
}
