package com.pinpop.auth.bootstrap.operations;

import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.infrastructure.observability.SafeAuthObservationRecorder;

/** Observes durable webhook handoff without retaining its subject or subject lookup. */
public final class ObservedUnlinkIngress implements AcceptUnlinkWebhookUseCase {

	private final AcceptUnlinkWebhookUseCase delegate;

	private final SafeAuthObservationRecorder observations;

	public ObservedUnlinkIngress(AcceptUnlinkWebhookUseCase delegate,
			AuthObservationPort observations) {
		this.delegate = delegate;
		this.observations = new SafeAuthObservationRecorder(observations);
	}

	@Override
	public Receipt accept(CanonicalKakaoSubject subject, UnlinkReferrer referrer,
			long requestStartedNanos) {
		Receipt receipt = this.delegate.accept(subject, referrer, requestStartedNanos);
		this.observations.record(Channel.PROVIDER, Stage.UNLINK_WEBHOOK,
				receipt.durable() ? Outcome.SUCCESS : Outcome.RETRYABLE_FAILURE,
				receipt.durable() ? Reason.NONE : Reason.DEPENDENCY_UNAVAILABLE,
				requestStartedNanos);
		return receipt;
	}
}
