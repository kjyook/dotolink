package com.pinpop.auth.application.service.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.IdentityLookup;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class LoginProfileCompatibilityTest {

	private static final UUID IDENTITY = UUID.randomUUID();

	private static final UUID PROFILE = UUID.randomUUID();

	private static final CanonicalKakaoSubject SUBJECT = new CanonicalKakaoSubject("42");

	private static final Instant BEFORE = Instant.parse("2026-08-21T00:00:00Z");

	@Test
	void legacyDurableNameIsReplacedWithoutChangingIdentityAndSameActiveNicknameIsInert() {
		JdkAuthCrypto crypto = crypto("old", "old=" + key(5));
		AuthPersistencePort persistence = mock(AuthPersistencePort.class);
		LoginServiceSupport support = new LoginServiceSupport(crypto, persistence);
		var legacy = support.sealIdentity(IDENTITY, PROFILE, SUBJECT, "mail@example.test", "Legacy Name");
		IdentityLookup identity = identity(legacy);
		when(persistence.replaceProfile(any(), any(), any(), any(), any())).thenReturn(true);
		support.refreshPersistedIdentity(identity, SUBJECT, "mail@example.test", "새 닉네임 😀", BEFORE.plusSeconds(1));
		ArgumentCaptor<EncryptedProfile> replacement = ArgumentCaptor.forClass(EncryptedProfile.class);
		verify(persistence).replaceProfile(org.mockito.ArgumentMatchers.eq(PROFILE),
				org.mockito.ArgumentMatchers.eq(legacy.profile()), org.mockito.ArgumentMatchers.eq(BEFORE),
				replacement.capture(), org.mockito.ArgumentMatchers.eq(BEFORE.plusSeconds(1)));
		assertDisplay(crypto, replacement.getValue(), "새 닉네임 😀");
		verify(persistence, never()).replaceIdentityCiphertext(any(), any(), any());

		AuthPersistencePort inert = mock(AuthPersistencePort.class);
		new LoginServiceSupport(crypto, inert).refreshPersistedIdentity(
				identity(new LoginServiceSupport.SealedIdentity(legacy.subject(), replacement.getValue())),
				SUBJECT, "mail@example.test", "새 닉네임 😀", BEFORE.plusSeconds(2));
		verify(inert, never()).replaceProfile(any(), any(), any(), any(), any());
	}

	@Test
	void identicalNicknameWithRetainedKeyIsReencryptedWithoutChangingBusinessTimestamp() {
		JdkAuthCrypto old = crypto("old", "old=" + key(5));
		JdkAuthCrypto rotating = crypto("new", "old=" + key(5) + ",new=" + key(7));
		AuthPersistencePort persistence = mock(AuthPersistencePort.class);
		var sealed = new LoginServiceSupport(old, persistence).sealIdentity(
				IDENTITY, PROFILE, SUBJECT, "mail@example.test", "새 닉네임 😀");
		when(persistence.replaceIdentityCiphertext(any(), any(), any())).thenReturn(true);
		when(persistence.replaceProfile(any(), any(), any(), any(), any())).thenReturn(true);
		new LoginServiceSupport(rotating, persistence).refreshPersistedIdentity(identity(sealed),
				SUBJECT, "mail@example.test", "새 닉네임 😀", BEFORE.plusSeconds(1));
		ArgumentCaptor<EncryptedProfile> replacement = ArgumentCaptor.forClass(EncryptedProfile.class);
		verify(persistence).replaceProfile(org.mockito.ArgumentMatchers.eq(PROFILE),
				org.mockito.ArgumentMatchers.eq(sealed.profile()), org.mockito.ArgumentMatchers.eq(BEFORE),
				replacement.capture(), org.mockito.ArgumentMatchers.eq(BEFORE));
		assertThat(replacement.getValue().name().keyId()).isEqualTo("new");
		assertDisplay(rotating, replacement.getValue(), "새 닉네임 😀");
	}

	@ParameterizedTest
	@ValueSource(strings = { "auth_signup_continuations", "auth_native_tickets" })
	void handoffRequiresNicknameContextAndRejectsLegacyAndTamperedCiphertext(String table) {
		JdkAuthCrypto crypto = crypto("old", "old=" + key(5));
		LoginServiceSupport support = new LoginServiceSupport(crypto, mock(AuthPersistencePort.class));
		UUID row = UUID.randomUUID();
		var fresh = support.sealHandoff(table, row, SUBJECT, "mail@example.test", "새 닉네임 😀");
		assertThat(support.openHandoff(table, row, fresh.subject(), fresh.profile()).nickname()
				.equals("새 닉네임 😀")).isTrue();
		var legacy = crypto.encrypt(EncryptionPurpose.PII,
				new AeadContext("profile-name", "kakao", table, row), "Legacy Name".getBytes(StandardCharsets.UTF_8));
		assertThatThrownBy(() -> support.openHandoff(table, row, fresh.subject(),
				new EncryptedProfile(fresh.profile().email(), legacy)))
				.isInstanceOf(LoginServiceSupport.InvalidHandoffException.class).hasNoCause();
		byte[] corrupted = fresh.profile().name().ciphertext();
		corrupted[0] ^= 1;
		var bad = new com.pinpop.auth.domain.model.EncryptedValue(fresh.profile().name().keyId(),
				fresh.profile().name().nonce(), corrupted);
		assertThatThrownBy(() -> support.openHandoff(table, row, fresh.subject(),
				new EncryptedProfile(fresh.profile().email(), bad)))
				.isInstanceOf(LoginServiceSupport.InvalidHandoffException.class).hasNoCause();
		assertThatThrownBy(() -> crypto.decrypt(EncryptionPurpose.PII,
				new AeadContext("profile-name", "kakao", table, row), fresh.profile().name()))
				.isInstanceOf(IllegalStateException.class);
	}

	private static IdentityLookup identity(LoginServiceSupport.SealedIdentity sealed) {
		return new IdentityLookup(AuthIdentityState.ACTIVE, UUID.randomUUID(), IDENTITY, PROFILE,
				AuthAccountStatus.ACTIVE, sealed.subject(), sealed.profile(), BEFORE);
	}

	private static void assertDisplay(JdkAuthCrypto crypto, EncryptedProfile profile, String expected) {
		byte[] bytes = crypto.decrypt(EncryptionPurpose.PII,
				new AeadContext("profile-name", "kakao", "auth_user_profiles", PROFILE), profile.name());
		try {
			assertThat(new String(bytes, StandardCharsets.UTF_8).equals(expected)).isTrue();
		}
		finally {
			Arrays.fill(bytes, (byte) 0);
		}
	}

	private static JdkAuthCrypto crypto(String active, String piiKeys) {
		return new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
				"credential=" + key(1), "credential", "binding=" + key(2), "binding", key(3),
				"attempt=" + key(4), "attempt", piiKeys, active, "retry=" + key(6), "retry"));
	}

	private static String key(int marker) {
		byte[] bytes = new byte[32];
		Arrays.fill(bytes, (byte) marker);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
