package com.pinpop.auth.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort.PiiIdentityHolder;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort.PiiProfileHolder;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PiiRekeyServiceTest {

	private static final UUID IDENTITY_ID =
			UUID.fromString("00000000-0000-0000-0000-000000000001");

	private static final UUID PROFILE_ID =
			UUID.fromString("00000000-0000-0000-0000-000000000002");

	@Test
	void identityProgressIsTheCommittedKeyIdAndReencryptsWithFreshOwnerMaterial() {
		JdkAuthCrypto oldCrypto = crypto("pii-old", "pii-old=" + key(7));
		JdkAuthCrypto rotating = crypto("pii-new", "pii-new=" + key(8) + ",pii-old=" + key(7));
		AeadContext owner = new AeadContext(
				"provider-subject", "kakao", "auth_oauth_identities", IDENTITY_ID);
		var stale = oldCrypto.encrypt(EncryptionPurpose.PII, owner,
				"42".getBytes(StandardCharsets.UTF_8));
		AuthMaintenancePort persistence = mock(AuthMaintenancePort.class);
		when(persistence.lockNextIdentityForRekey("pii-new"))
			.thenReturn(Optional.of(new PiiIdentityHolder(IDENTITY_ID, stale)));
		when(persistence.replaceIdentityCiphertext(any(), any())).thenReturn(true);

		assertThat(new PiiRekeyService(
				directTransactions(), persistence, rotating).rekeyOneIdentity()).isTrue();

		var replacement = org.mockito.ArgumentCaptor
			.forClass(com.pinpop.auth.domain.model.EncryptedValue.class);
		verify(persistence).replaceIdentityCiphertext(any(), replacement.capture());
		assertThat(replacement.getValue().keyId()).isEqualTo("pii-new");
		assertThat(rotating.decrypt(EncryptionPurpose.PII, owner, replacement.getValue()))
			.asString(StandardCharsets.UTF_8).isEqualTo("42");
	}

	@ParameterizedTest
	@ValueSource(strings = { "Legacy Name", "새 닉네임 😀" })
	void profileRekeyPreservesBusinessTimestampAndUsesNoExternalCursor(String displayText) {
		JdkAuthCrypto oldCrypto = crypto("pii-old", "pii-old=" + key(7));
		JdkAuthCrypto rotating = crypto("pii-new", "pii-new=" + key(8) + ",pii-old=" + key(7));
		Instant updatedAt = Instant.parse("2026-08-18T00:00:00Z");
		AeadContext emailOwner = new AeadContext(
				"profile-email", "kakao", "auth_user_profiles", PROFILE_ID);
		AeadContext nameOwner = new AeadContext(
				"profile-name", "kakao", "auth_user_profiles", PROFILE_ID);
		EncryptedProfile stale = new EncryptedProfile(
				oldCrypto.encrypt(EncryptionPurpose.PII, emailOwner,
						"mail@example.test".getBytes(StandardCharsets.UTF_8)),
				oldCrypto.encrypt(EncryptionPurpose.PII, nameOwner,
						displayText.getBytes(StandardCharsets.UTF_8)));
		PiiProfileHolder holder = new PiiProfileHolder(PROFILE_ID, stale, updatedAt);
		AuthMaintenancePort persistence = mock(AuthMaintenancePort.class);
		when(persistence.lockNextProfileForRekey("pii-new"))
			.thenReturn(Optional.of(holder));
		when(persistence.replaceProfileCiphertext(any(), any())).thenReturn(true);

		assertThat(new PiiRekeyService(
				directTransactions(), persistence, rotating).rekeyOneProfile()).isTrue();

		var replacement = org.mockito.ArgumentCaptor.forClass(EncryptedProfile.class);
		verify(persistence).replaceProfileCiphertext(org.mockito.ArgumentMatchers.eq(holder), replacement.capture());
		assertThat(new String(rotating.decrypt(EncryptionPurpose.PII, nameOwner,
				replacement.getValue().name()), StandardCharsets.UTF_8).equals(displayText)).isTrue();
		assertThat(new String(rotating.decrypt(EncryptionPurpose.PII, emailOwner,
				replacement.getValue().email()), StandardCharsets.UTF_8).equals("mail@example.test")).isTrue();
		assertThat(PiiRekeyService.identifierFreeProgressMarker("pii-new"))
			.asString(StandardCharsets.US_ASCII).isEqualTo("pii-new");
	}

	@Test
	void profileRekeyChangesOnlyTheStaleFieldAndPreservesTheActiveSibling() {
		JdkAuthCrypto oldCrypto = crypto("pii-old", "pii-old=" + key(7));
		JdkAuthCrypto rotating = crypto("pii-new", "pii-new=" + key(8) + ",pii-old=" + key(7));
		AeadContext emailOwner = new AeadContext(
				"profile-email", "kakao", "auth_user_profiles", PROFILE_ID);
		AeadContext nameOwner = new AeadContext(
				"profile-name", "kakao", "auth_user_profiles", PROFILE_ID);
		var staleEmail = oldCrypto.encrypt(EncryptionPurpose.PII, emailOwner,
				"mail@example.test".getBytes(StandardCharsets.UTF_8));
		var activeName = rotating.encrypt(EncryptionPurpose.PII, nameOwner,
				"name".getBytes(StandardCharsets.UTF_8));
		EncryptedProfile mixed = new EncryptedProfile(staleEmail, activeName);
		PiiProfileHolder holder = new PiiProfileHolder(PROFILE_ID, mixed, Instant.EPOCH);
		AuthMaintenancePort persistence = mock(AuthMaintenancePort.class);
		when(persistence.lockNextProfileForRekey("pii-new"))
			.thenReturn(Optional.of(holder));
		when(persistence.replaceProfileCiphertext(any(), any())).thenReturn(true);

		assertThat(new PiiRekeyService(
				directTransactions(), persistence, rotating).rekeyOneProfile()).isTrue();

		var replacement = org.mockito.ArgumentCaptor.forClass(EncryptedProfile.class);
		verify(persistence).replaceProfileCiphertext(
				org.mockito.ArgumentMatchers.eq(holder), replacement.capture());
		assertThat(replacement.getValue().email().keyId()).isEqualTo("pii-new");
		assertThat(rotating.decrypt(
				EncryptionPurpose.PII, emailOwner, replacement.getValue().email()))
			.asString(StandardCharsets.UTF_8).isEqualTo("mail@example.test");
		assertThat(replacement.getValue().name()).isEqualTo(activeName);
	}

	@Test
	void profileRekeyErasesTheFirstPlaintextWhenTheSecondDecryptFails() {
		JdkAuthCrypto oldCrypto = crypto("pii-old", "pii-old=" + key(7));
		AeadContext emailOwner = new AeadContext(
				"profile-email", "kakao", "auth_user_profiles", PROFILE_ID);
		AeadContext nameOwner = new AeadContext(
				"profile-name", "kakao", "auth_user_profiles", PROFILE_ID);
		EncryptedProfile stale = new EncryptedProfile(
				oldCrypto.encrypt(EncryptionPurpose.PII, emailOwner,
						"mail@example.test".getBytes(StandardCharsets.UTF_8)),
				oldCrypto.encrypt(EncryptionPurpose.PII, nameOwner,
						"name".getBytes(StandardCharsets.UTF_8)));
		PiiProfileHolder holder = new PiiProfileHolder(PROFILE_ID, stale, Instant.EPOCH);
		byte[] exposedEmail = "mail@example.test".getBytes(StandardCharsets.UTF_8);
		AuthMaintenancePort persistence = mock(AuthMaintenancePort.class);
		AuthCryptoPort failingCrypto = mock(AuthCryptoPort.class);
		when(failingCrypto.activeKeyId(EncryptionPurpose.PII)).thenReturn("pii-new");
		when(persistence.lockNextProfileForRekey("pii-new")).thenReturn(Optional.of(holder));
		when(failingCrypto.decrypt(EncryptionPurpose.PII, emailOwner, stale.email()))
			.thenReturn(exposedEmail);
		when(failingCrypto.decrypt(EncryptionPurpose.PII, nameOwner, stale.name()))
			.thenThrow(new IllegalStateException("tampered name"));

		assertThatThrownBy(() -> new PiiRekeyService(
				directTransactions(), persistence, failingCrypto).rekeyOneProfile())
			.isInstanceOf(IllegalStateException.class);
		assertThat(exposedEmail).containsOnly((byte) 0);
		verify(persistence, never()).replaceProfileCiphertext(any(), any());
	}

	private static JdkAuthCrypto crypto(String activePii, String piiKeys) {
		return new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
				"credential=" + key(1), "credential",
				"binding=" + key(2), "binding", key(3),
				"attempt=" + key(4), "attempt",
				piiKeys, activePii,
				"retry=" + key(5), "retry"));
	}

	private static String key(int value) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) value);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static AuthTransactionPort directTransactions() {
		return new AuthTransactionPort() {
			@Override
			public <T> T required(Supplier<T> action) {
				return action.get();
			}

			@Override
			public void required(Runnable action) {
				action.run();
			}
		};
	}
}
