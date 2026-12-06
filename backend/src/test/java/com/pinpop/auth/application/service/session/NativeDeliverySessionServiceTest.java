package com.pinpop.auth.application.service.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import org.junit.jupiter.api.Test;

class NativeDeliverySessionServiceTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
	private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000002");

	@Test
	void preservesTheAuthOwnedTriStateAndCurrentPolicyTuple() {
		AuthSessionPersistencePort persistence = mock(AuthSessionPersistencePort.class);
		when(persistence.nativeDeliverySessionDisposition(
				OWNER, SESSION, "terms-v1", "privacy-v1"))
				.thenReturn(CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE);
		var service = new NativeDeliverySessionService(
				persistence, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThat(service.check(OWNER, SESSION))
				.isEqualTo(CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE);
		verify(persistence).nativeDeliverySessionDisposition(
				OWNER, SESSION, "terms-v1", "privacy-v1");
	}

	@Test
	void mapsMissingIdentityAndPersistenceFailureToTemporaryUnavailable() {
		AuthSessionPersistencePort persistence = mock(AuthSessionPersistencePort.class);
		when(persistence.nativeDeliverySessionDisposition(
				OWNER, SESSION, "terms-v1", "privacy-v1"))
				.thenThrow(new IllegalStateException("database unavailable"));
		var service = new NativeDeliverySessionService(
				persistence, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThat(service.check(null, SESSION))
				.isEqualTo(CheckNativeDeliverySessionUseCase.Disposition.TEMPORARILY_UNAVAILABLE);
		assertThat(service.check(OWNER, SESSION))
				.isEqualTo(CheckNativeDeliverySessionUseCase.Disposition.TEMPORARILY_UNAVAILABLE);
	}
}
