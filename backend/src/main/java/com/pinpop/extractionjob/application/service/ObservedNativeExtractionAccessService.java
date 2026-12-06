package com.pinpop.extractionjob.application.service;

import java.util.Locale;
import java.util.Objects;

import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation.Operation;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation.Outcome;

/** Counts grant mutation results without changing them. */
public final class ObservedNativeExtractionAccessService implements NativeExtractionAccessUseCase {

	private final NativeExtractionAccessUseCase delegate;
	private final NativeExtractionAccessObservation observation;
	private final NativeExtractionAccessObservation.ReliefSignal relief;

	public ObservedNativeExtractionAccessService(NativeExtractionAccessUseCase delegate,
			NativeExtractionAccessObservation observation) {
		this(delegate, observation, new NativeExtractionAccessObservation.ReliefSignal());
	}

	public ObservedNativeExtractionAccessService(NativeExtractionAccessUseCase delegate,
			NativeExtractionAccessObservation observation, NativeExtractionAccessObservation.ReliefSignal relief) {
		this.delegate = Objects.requireNonNull(delegate, "delegate");
		this.observation = Objects.requireNonNull(observation, "observation");
		this.relief = Objects.requireNonNull(relief, "relief");
	}

	@Override
	public GrantResult issueGrant(IssueGrantCommand command) {
		boolean expectedZero = command != null && command.expectedGrantGeneration() == 0;
		String channel = command != null && command.deviceRegistrationId() != null ? "bound" : "unbound";
		GrantResult result;
		this.relief.clear();
		boolean relieved;
		try {
			result = this.delegate.issueGrant(command);
		}
		catch (RuntimeException exception) {
			this.relief.consume();
			record(Operation.ISSUE, Outcome.ERROR, "none", expectedZero, channel);
			throw exception;
		}
		relieved = this.relief.consume();
		if (result instanceof GrantIssued) {
			record(Operation.ISSUE, relieved ? Outcome.RELIEVED : Outcome.ISSUED, "none", expectedZero, channel);
		}
		else if (result instanceof AccessRejected rejected) {
			record(Operation.ISSUE, Outcome.REJECTED, reason(rejected.reason()), expectedZero, channel);
		}
		return result;
	}

	@Override
	public Reason revokeGrant(RevokeGrantCommand command) {
		boolean expectedZero = command != null && command.expectedGrantGeneration() == 0;
		Reason result;
		try {
			result = this.delegate.revokeGrant(command);
		}
		catch (RuntimeException exception) {
			record(Operation.REVOKE, Outcome.ERROR, "none", expectedZero, "none");
			throw exception;
		}
		record(Operation.REVOKE, result == Reason.OK ? Outcome.REVOKED : Outcome.REJECTED,
				result == Reason.OK || result == null ? "none" : reason(result), expectedZero, "none");
		return result;
	}

	@Override
	public DeviceResult putDevice(PutDeviceCommand command) {
		return this.delegate.putDevice(command);
	}

	@Override
	public Reason deleteDevice(DeleteDeviceCommand command) {
		return this.delegate.deleteDevice(command);
	}

	@Override
	public GrantAuthentication authenticateGrant(String credential) {
		return this.delegate.authenticateGrant(credential);
	}

	private static String reason(Reason reason) {
		return reason == null || reason == Reason.OK ? "none" : reason.name().toLowerCase(Locale.ROOT);
	}

	private void record(Operation operation, Outcome outcome, String reason, boolean expectedZero, String channel) {
		try {
			this.observation.grantMutation(operation, outcome, reason, expectedZero, channel);
		}
		catch (RuntimeException ignored) {
			// Observation never changes the grant result.
		}
	}
}
