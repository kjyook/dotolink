package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageLease;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservationPort;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.Test;

class WalkingRouteProviderConcurrencyTest {

	@Test
	void walkingRouteOwnsExactlyOneDirectKakaoDispatch() {
		BoundedProviderConcurrencyCoordinator coordinator =
				new BoundedProviderConcurrencyCoordinator(
						ProviderConcurrencyMode.PROVIDER_SCOPED,
						ProviderConcurrencyObservationPort.noOp());
		long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
		AdmissionLease request = ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(
						ProviderRoute.WALKING_ROUTE, deadline, () -> false))).lease();
		StageLease stage = ((StageAdmissionResult.Granted) coordinator.acquireStage(
				new StageAdmissionCommand(
						request, ProviderStage.KAKAO, deadline, () -> false))).lease();
		stage.bindExecutionOwner();
		stage.recordDispatch(1);
		assertThatThrownBy(() -> stage.recordDispatch(2))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("exactly once");
		stage.complete("SUCCEEDED", "NONE");
		stage.close();
		assertThatThrownBy(() -> coordinator.acquireStage(new StageAdmissionCommand(
				request, ProviderStage.KAKAO, deadline, () -> false)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("order");
		request.close();
		coordinator.close();
		assertThat(request.isActive()).isFalse();
	}
}
