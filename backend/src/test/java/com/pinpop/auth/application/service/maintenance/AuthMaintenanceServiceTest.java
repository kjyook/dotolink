package com.pinpop.auth.application.service.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase.MaintenanceResult;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort.ExpiredSession;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort.PiiProfileHolder;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AuthMaintenanceServiceTest {

	private static final Instant NOW = Instant.parse("2026-08-19T00:00:00Z");

	@Test
	void cleanupUsesDbDerivedCandidatesAndTimeWithBoundedCounts() {
		AuthMaintenancePort maintenance = mock(AuthMaintenancePort.class);
		AuthPersistencePort persistence = mock(AuthPersistencePort.class);
		ExpiredSession idle = new ExpiredSession(UUID.randomUUID(),
				AuthSessionClosedReason.IDLE_EXPIRED, NOW);
		ExpiredSession pending = new ExpiredSession(UUID.randomUUID(),
				AuthSessionClosedReason.NATIVE_CONFIRMATION_TIMEOUT, NOW);
		when(maintenance.lockNextExpiredActiveSession())
				.thenReturn(Optional.of(idle), Optional.empty());
		when(maintenance.lockNextUnconfirmedNativeSession())
				.thenReturn(Optional.of(pending), Optional.empty());
		when(maintenance.revokeExpiredSession(any())).thenReturn(true);
		when(persistence.databaseNow()).thenReturn(NOW);
		when(maintenance.eraseExpiredReversibleMaterial(NOW, 10)).thenReturn(2);
		when(maintenance.cleanExpiredUnlinkFences(NOW, 10)).thenReturn(3);
		when(maintenance.deleteReceiptMetadataDueBy(NOW.plusSeconds(30), 10)).thenReturn(4);
		when(maintenance.deleteTemporaryMetadata(NOW, 10)).thenReturn(5);
		when(maintenance.deleteTerminalSessions(NOW, 10)).thenReturn(6);

		MaintenanceResult result = new AuthMaintenanceService(directTransactions(), maintenance,
				persistence).run(10);

		assertThat(result).isEqualTo(new MaintenanceResult(1, 1, 2, 3, 4, 5, 6));
		verify(maintenance).revokeExpiredSession(idle);
		verify(maintenance).revokeExpiredSession(pending);
		verify(maintenance).deleteReceiptMetadataDueBy(NOW.plusSeconds(30), 10);
	}

	@Test
	void cleanupClassesUseIndependentTransactionsAndLaterClassesRunAfterFailure() {
		AuthMaintenancePort maintenance = mock(AuthMaintenancePort.class);
		AuthPersistencePort persistence = mock(AuthPersistencePort.class);
		AtomicInteger transactions = new AtomicInteger();
		when(persistence.databaseNow()).thenReturn(NOW);
		when(maintenance.lockNextExpiredActiveSession()).thenReturn(Optional.empty());
		when(maintenance.lockNextUnconfirmedNativeSession()).thenReturn(Optional.empty());
		when(maintenance.eraseExpiredReversibleMaterial(NOW, 10))
				.thenThrow(new IllegalStateException("reversible cleanup failed"));
		when(maintenance.cleanExpiredUnlinkFences(NOW, 10))
				.thenThrow(new IllegalStateException("fence cleanup failed"));
		when(maintenance.deleteReceiptMetadataDueBy(NOW.plusSeconds(30), 10)).thenReturn(3);
		when(maintenance.deleteTemporaryMetadata(NOW, 10)).thenReturn(4);
		when(maintenance.deleteTerminalSessions(NOW, 10)).thenReturn(5);

		assertThatThrownBy(() -> new AuthMaintenanceService(
				countingTransactions(transactions), maintenance, persistence).run(10))
				.isInstanceOfSatisfying(IllegalStateException.class, failure -> {
					assertThat(failure).hasMessage("reversible cleanup failed");
					assertThat(failure.getSuppressed()).singleElement()
							.satisfies(suppressed -> assertThat(suppressed)
									.hasMessage("fence cleanup failed"));
				});

		assertThat(transactions).hasValue(7);
		verify(maintenance).lockNextExpiredActiveSession();
		verify(maintenance).lockNextUnconfirmedNativeSession();
		verify(maintenance).cleanExpiredUnlinkFences(NOW, 10);
		verify(maintenance).deleteReceiptMetadataDueBy(NOW.plusSeconds(30), 10);
		verify(maintenance).deleteTemporaryMetadata(NOW, 10);
		verify(maintenance).deleteTerminalSessions(NOW, 10);
	}

	@Test
	void profileRekeyChangesOnlyStaleFieldAndPreservesActiveCiphertext() {
		UUID id = UUID.randomUUID();
		JdkAuthCrypto old = crypto("old", "old=" + key(7));
		JdkAuthCrypto rotating = crypto("active", "active=" + key(8) + ",old=" + key(7));
		AeadContext emailOwner = new AeadContext("profile-email", "kakao",
				"auth_user_profiles", id);
		AeadContext nameOwner = new AeadContext("profile-name", "kakao",
				"auth_user_profiles", id);
		var staleEmail = old.encrypt(EncryptionPurpose.PII, emailOwner,
				"mail@example.test".getBytes(StandardCharsets.UTF_8));
		var activeName = rotating.encrypt(EncryptionPurpose.PII, nameOwner,
				"name".getBytes(StandardCharsets.UTF_8));
		PiiProfileHolder holder = new PiiProfileHolder(id,
				new EncryptedProfile(staleEmail, activeName), NOW);
		AuthMaintenancePort maintenance = mock(AuthMaintenancePort.class);
		when(maintenance.lockNextProfileForRekey("active")).thenReturn(Optional.of(holder));
		when(maintenance.replaceProfileCiphertext(any(), any())).thenReturn(true);

		assertThat(new AuthPiiRekeyService(directTransactions(), maintenance, rotating)
				.rekeyOneProfile()).isTrue();

		ArgumentCaptor<EncryptedProfile> replacement =
				ArgumentCaptor.forClass(EncryptedProfile.class);
		verify(maintenance).replaceProfileCiphertext(any(), replacement.capture());
		assertThat(replacement.getValue().email().keyId()).isEqualTo("active");
		assertThat(replacement.getValue().name()).isEqualTo(activeName);
	}

	private static JdkAuthCrypto crypto(String activePii, String piiKeys) {
		return new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
				"credential=" + key(1), "credential",
				"binding=" + key(2), "binding", key(3),
				"attempt=" + key(4), "attempt",
				piiKeys, activePii,
				"retry=" + key(5), "retry"));
	}

	private static String key(int marker) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) marker);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static AuthTransactionPort directTransactions() {
		return countingTransactions(new AtomicInteger());
	}

	private static AuthTransactionPort countingTransactions(AtomicInteger count) {
		return new AuthTransactionPort() {
			@Override
			public <T> T required(Supplier<T> action) {
				count.incrementAndGet();
				return action.get();
			}

			@Override
			public void required(Runnable action) {
				count.incrementAndGet();
				action.run();
			}
		};
	}
}
