package com.pinpop.auth.bootstrap.operations;

import com.pinpop.auth.application.port.in.account.AccountWithdrawalUseCase;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.infrastructure.observability.AuthSessionChannelResolver;
import com.pinpop.auth.infrastructure.observability.SafeAuthObservationRecorder;
import com.pinpop.auth.infrastructure.observability.WithdrawalObservationContext;

/** Binds day-0 observation to the initiating session channel and clears it in all paths. */
public final class ObservedAccountWithdrawal implements AccountWithdrawalUseCase {

	private final AccountWithdrawalUseCase delegate;

	private final AuthSessionChannelResolver channels;

	private final WithdrawalObservationContext context;

	private final SafeAuthObservationRecorder observations;

	public ObservedAccountWithdrawal(AccountWithdrawalUseCase delegate,
			AuthSessionChannelResolver channels, WithdrawalObservationContext context,
			AuthObservationPort observations) {
		this.delegate = delegate;
		this.channels = channels;
		this.context = context;
		this.observations = new SafeAuthObservationRecorder(observations);
	}

	@Override
	public Result withdraw(RequestPrincipal principal, boolean confirmed) {
		var details = this.channels.resolveContext(principal.sessionId());
        var channel = details.map(com.pinpop.auth.infrastructure.observability.AuthSessionChannelResolver.Context::channel);
		if (channel.isEmpty()) {
			return this.delegate.withdraw(principal, confirmed);
		}
		long started = System.nanoTime();
		try (var scope = this.context.open(channel.orElseThrow())) {
			Result result = this.delegate.withdraw(principal, confirmed);
			WithdrawalObservationContext.Entry entry = this.context.current();
			if (!entry.providerObserved()) {
				this.observations.record(entry.channel(), Stage.WITHDRAWAL,
						result == Result.DELETED ? Outcome.SUCCESS : result == Result.DELETED_PROVIDER_ACTION_REQUIRED
                                ? Outcome.TERMINAL_FAILURE : Outcome.RETRYABLE_FAILURE,
						result == Result.DELETED ? Reason.NONE : Reason.UNEXPECTED, details.orElseThrow().provider(), started);
			}
			return result;
		}
	}
}
