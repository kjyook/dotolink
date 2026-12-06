package com.pinpop.extractionjob.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation.Operation;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation.Outcome;
import org.junit.jupiter.api.Test;

class ObservedNativeExtractionAccessServiceTest {

	private final List<String> events = new ArrayList<>();
	private final NativeExtractionAccessObservation recorder = (operation, outcome, reason, expectedZero, channel) ->
			this.events.add(operation + ":" + outcome + ":" + reason + ":" + (expectedZero ? "zero" : "positive") + ":" + channel);

	@Test
	void everyIssueResultIsCountedOnceWithClosedValuesAndReturnedUnchanged() {
		var issued = new NativeExtractionAccessUseCase.GrantIssued("ppig1_x", 1, Instant.EPOCH);
		var relieved = new NativeExtractionAccessUseCase.GrantIssued("ppig1_y", 1, Instant.EPOCH);
		var rejected = new NativeExtractionAccessUseCase.AccessRejected(
				NativeExtractionAccessUseCase.Reason.GRANT_GENERATION_CONFLICT);
		var signal = new NativeExtractionAccessObservation.ReliefSignal();
		signal.mark(); // A stale mark from an earlier call never leaks into the next result.

		assertThat(new ObservedNativeExtractionAccessService(delegate(command -> issued, NativeExtractionAccessUseCase.Reason.OK),
				this.recorder, signal).issueGrant(issue(0, null))).isSameAs(issued);
		assertThat(new ObservedNativeExtractionAccessService(delegate(command -> { signal.mark(); return relieved; },
				NativeExtractionAccessUseCase.Reason.OK), this.recorder, signal).issueGrant(issue(0, null))).isSameAs(relieved);
		assertThat(service(command -> rejected).issueGrant(issue(3, UUID.randomUUID()))).isSameAs(rejected);

		assertThat(this.events).containsExactly(
				"ISSUE:ISSUED:none:zero:unbound",
				"ISSUE:RELIEVED:none:zero:unbound",
				"ISSUE:REJECTED:grant_generation_conflict:positive:bound");
	}

	@Test
	void everyReasonMapsToItsLowerCaseNameAndRevokeUsesNoChannel() {
		for (var reason : NativeExtractionAccessUseCase.Reason.values()) {
			var service = new ObservedNativeExtractionAccessService(delegate(command -> null, reason), this.recorder);
			assertThat(service.revokeGrant(new NativeExtractionAccessUseCase.RevokeGrantCommand(
					UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1))).isEqualTo(reason);
		}
		assertThat(this.events).first().isEqualTo("REVOKE:REVOKED:none:positive:none");
		assertThat(this.events).contains("REVOKE:REJECTED:idempotency_conflict:positive:none",
				"REVOKE:REJECTED:feature_unavailable:positive:none");
		assertThat(this.events).hasSize(NativeExtractionAccessUseCase.Reason.values().length);
	}

	@Test
	void delegateFailureIsCountedAsErrorAndRethrownWhileObservationFailureIsIgnored() {
		var failure = new IllegalStateException("private detail");
		var service = service(command -> { throw failure; });
		assertThatThrownBy(() -> service.issueGrant(issue(0, null))).isSameAs(failure);
		assertThat(this.events).containsExactly("ISSUE:ERROR:none:zero:unbound");

		var issued = new NativeExtractionAccessUseCase.GrantIssued("ppig1_x", 1, Instant.EPOCH);
		var broken = new ObservedNativeExtractionAccessService(delegate(command -> issued, null),
				(operation, outcome, reason, expectedZero, channel) -> { throw new IllegalStateException(); });
		assertThat(broken.issueGrant(issue(0, null))).isSameAs(issued);
	}

	@Test
	void nonGrantOperationsPassThroughUnobserved() {
		var service = service(command -> null);
		assertThat(service.deleteDevice(null)).isEqualTo(NativeExtractionAccessUseCase.Reason.NOT_FOUND);
		assertThat(this.events).isEmpty();
		assertThat(Operation.values()).hasSize(2);
		assertThat(Outcome.values()).hasSize(5);
	}

	private ObservedNativeExtractionAccessService service(
			Function<NativeExtractionAccessUseCase.IssueGrantCommand, NativeExtractionAccessUseCase.GrantResult> issue) {
		return new ObservedNativeExtractionAccessService(delegate(issue, NativeExtractionAccessUseCase.Reason.OK), this.recorder);
	}

	private static NativeExtractionAccessUseCase.IssueGrantCommand issue(long expected, UUID device) {
		return new NativeExtractionAccessUseCase.IssueGrantCommand(UUID.randomUUID(), UUID.randomUUID(),
				UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), expected, device);
	}

	private static NativeExtractionAccessUseCase delegate(
			Function<NativeExtractionAccessUseCase.IssueGrantCommand, NativeExtractionAccessUseCase.GrantResult> issue,
			NativeExtractionAccessUseCase.Reason revoke) {
		return new NativeExtractionAccessUseCase() {
			@Override public GrantResult issueGrant(IssueGrantCommand command) { return issue.apply(command); }
			@Override public Reason revokeGrant(RevokeGrantCommand command) { return revoke; }
			@Override public DeviceResult putDevice(PutDeviceCommand command) { return null; }
			@Override public Reason deleteDevice(DeleteDeviceCommand command) { return Reason.NOT_FOUND; }
			@Override public GrantAuthentication authenticateGrant(String credential) { return null; }
		};
	}
}
