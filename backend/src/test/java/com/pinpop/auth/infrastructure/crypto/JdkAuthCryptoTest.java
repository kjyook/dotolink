package com.pinpop.auth.infrastructure.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumSet;
import java.util.UUID;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.CanonicalAppleSubject;
import com.pinpop.auth.domain.model.EncryptedValue;

import org.junit.jupiter.api.Test;

class JdkAuthCryptoTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000126");

	@Test
	void issuesExactOpaqueCredentialsAndEvaluatesEveryRetainedDigestKey() {
		JdkAuthCrypto crypto = crypto();

		for (CredentialKind kind : EnumSet.allOf(CredentialKind.class)) {
			var issued = crypto.issueCredential(kind);

			assertThat(issued.wireValue()).startsWith(kind.prefix());
			assertThat(issued.wireValue()).hasSize(kind.prefix().length() + 43);
			assertThat(crypto.credentialCandidates(kind, issued.wireValue()))
				.hasSize(3)
				.anySatisfy(candidate -> {
					assertThat(candidate.keyId()).isEqualTo("credential-active");
					assertThat(crypto.constantTimeEquals(candidate.digest(), issued.digest().digest()))
						.isTrue();
				});
		}
	}

	@Test
	void credentialParsingRejectsWrongKindLengthAndNonCanonicalBase64Url() {
		JdkAuthCrypto crypto = crypto();
		String access = crypto.issueCredential(CredentialKind.ACCESS).wireValue();

		assertThatThrownBy(() -> crypto.issueCredential(null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> crypto.credentialCandidates(null, access))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> crypto.credentialCandidates(CredentialKind.REFRESH, access))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> crypto.credentialCandidates(CredentialKind.ACCESS,
				access.substring(0, access.length() - 1)))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> crypto.credentialCandidates(CredentialKind.ACCESS,
				CredentialKind.ACCESS.prefix() + "_".repeat(43)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void bindingAndSubjectLookupPurposesAreDomainSeparatedAndStable() {
		JdkAuthCrypto crypto = crypto();
		String value = "same-private-input";

		assertThat(EnumSet.allOf(BindingKind.class).stream()
				.map(kind -> Base64.getEncoder().encodeToString(
						crypto.bindingDigest(kind, value).digest())))
				.doesNotHaveDuplicates();
		assertThat(crypto.bindingCandidates(BindingKind.LOGIN_BROWSER, value))
				.hasSize(2)
				.contains(crypto.bindingDigest(BindingKind.LOGIN_BROWSER, value));

		var first = crypto.subjectLookup(new CanonicalKakaoSubject("42"));
		var second = crypto.subjectLookup(new CanonicalKakaoSubject("42"));
		var other = crypto.subjectLookup(new CanonicalKakaoSubject("43"));
		assertThat(first.keyId()).isEqualTo("subject-lookup-v1");
		assertThat(first.hmac()).containsExactly(second.hmac());
		assertThat(first.hmac()).isNotEqualTo(other.hmac());
		assertThat(crypto.subjectLookupSentinel()).containsExactly(
				new JdkAuthCrypto(configuration()).subjectLookupSentinel());
	}

	@Test
	void refreshRequestUsesTheExactApprovedHmacDomain() {
		JdkAuthCrypto crypto = crypto();
		String requestId = "00000000-0000-0000-0000-000000000020";

		assertThat(Base64.getEncoder().encodeToString(
				crypto.bindingDigest(BindingKind.REFRESH_REQUEST, requestId).digest()))
			.isEqualTo("Tm5fiwAAbGF+GTHRXaK/iPFT7Ncw8e0I7DYiPxWGcR4=");
		assertThat(crypto.bindingCandidates(BindingKind.REFRESH_REQUEST, requestId))
			.hasSize(2)
			.contains(crypto.bindingDigest(BindingKind.REFRESH_REQUEST, requestId));
	}

	@Test
	void aesGcmBindsPurposeKindProviderTableAndOwnerAndFailsClosed() {
		JdkAuthCrypto crypto = crypto();
		AeadContext owner = new AeadContext(
				"profile-email", "kakao", "auth_user_profiles", OWNER);
		byte[] plaintext = "private@example.test".getBytes(StandardCharsets.UTF_8);
		EncryptedValue encrypted = crypto.encrypt(EncryptionPurpose.PII, owner, plaintext);

		assertThat(crypto.decrypt(EncryptionPurpose.PII, owner, encrypted))
			.containsExactly(plaintext);
		assertThatThrownBy(() -> crypto.decrypt(EncryptionPurpose.PII,
				new AeadContext("profile-name", "kakao", "auth_user_profiles", OWNER), encrypted))
			.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> crypto.decrypt(EncryptionPurpose.RETRY_ENVELOPE,
				owner, encrypted)).isInstanceOf(IllegalStateException.class);

		byte[] tampered = encrypted.ciphertext();
		tampered[0] ^= 1;
		assertThatThrownBy(() -> crypto.decrypt(EncryptionPurpose.PII, owner,
				new EncryptedValue(encrypted.keyId(), encrypted.nonce(), tampered)))
			.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> crypto.decrypt(EncryptionPurpose.PII, owner,
				new EncryptedValue("retired", encrypted.nonce(), encrypted.ciphertext())))
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void parserRequiresOneActiveAndAtMostTwoRetainedKeysWithCrossPurposeSeparation() {
		JdkAuthCrypto.Configuration valid = configuration();
		assertThat(new JdkAuthCrypto(valid)).isNotNull();

		assertThatThrownBy(() -> new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
				valid.credentialKeys() + ",fourth=" + key(12), "credential-active",
				valid.bindingKeys(), valid.bindingActiveKeyId(), valid.subjectLookupKey(),
				valid.loginAttemptKeys(), valid.loginAttemptActiveKeyId(), valid.piiKeys(),
				valid.piiActiveKeyId(), valid.retryEnvelopeKeys(),
				valid.retryEnvelopeActiveKeyId())))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
				valid.credentialKeys(), "missing", valid.bindingKeys(),
				valid.bindingActiveKeyId(), valid.subjectLookupKey(), valid.loginAttemptKeys(),
				valid.loginAttemptActiveKeyId(), valid.piiKeys(), valid.piiActiveKeyId(),
				valid.retryEnvelopeKeys(), valid.retryEnvelopeActiveKeyId())))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
				valid.credentialKeys(), valid.credentialActiveKeyId(),
				"binding-active=" + key(1), "binding-active", valid.subjectLookupKey(),
				valid.loginAttemptKeys(), valid.loginAttemptActiveKeyId(), valid.piiKeys(),
				valid.piiActiveKeyId(), valid.retryEnvelopeKeys(),
				valid.retryEnvelopeActiveKeyId())))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("cannot be reused");
	}


    @Test
    void appleSubjectAndTokenAreSeparatedFromKakaoAndEveryOtherPurpose() {
        var old = configuration();
        var configured = new JdkAuthCrypto.Configuration(old.credentialKeys(), old.credentialActiveKeyId(),
                old.bindingKeys(), old.bindingActiveKeyId(), old.subjectLookupKey(), old.loginAttemptKeys(),
                old.loginAttemptActiveKeyId(), old.piiKeys(), old.piiActiveKeyId(), old.retryEnvelopeKeys(),
                old.retryEnvelopeActiveKeyId(), "apple=" + key(15), "apple");
        var crypto = new JdkAuthCrypto(configured);
        assertThat(crypto.subjectLookup(new CanonicalAppleSubject("42")))
                .isNotEqualTo(crypto.subjectLookup(new CanonicalKakaoSubject("42")));
        assertThat(crypto.subjectLookup(new CanonicalKakaoSubject("42")))
                .isEqualTo(crypto().subjectLookup(new CanonicalKakaoSubject("42")));
        var continuation = new AeadContext("apple-refresh-token-v1", "apple", "auth_signup_continuations", OWNER);
        var identity = new AeadContext("apple-refresh-token-v1", "apple", "auth_oauth_identities", OWNER);
        byte[] token = "synthetic-refresh".getBytes(StandardCharsets.US_ASCII);
        var sealed = crypto.encrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, continuation, token);
        assertThat(crypto.decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, continuation, sealed)).containsExactly(token);
        assertThatThrownBy(() -> crypto.decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, identity, sealed)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt(EncryptionPurpose.PII, continuation, sealed)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto().encrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, identity, token)).isInstanceOf(IllegalStateException.class);
        assertThat(configured.toString()).doesNotContain(key(15));
        assertThatThrownBy(() -> new CanonicalAppleSubject(" subject ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CanonicalAppleSubject("한글")).isInstanceOf(IllegalArgumentException.class);
    }

	private static JdkAuthCrypto crypto() {
		return new JdkAuthCrypto(configuration());
	}

	private static JdkAuthCrypto.Configuration configuration() {
		return new JdkAuthCrypto.Configuration(
				"credential-active=" + key(1) + ",credential-read=" + key(2)
						+ ",credential-old=" + key(3),
				"credential-active",
				"binding-active=" + key(4) + ",binding-read=" + key(9),
				"binding-active", key(5),
				"attempt-active=" + key(6), "attempt-active",
				"pii-active=" + key(7), "pii-active",
				"retry-active=" + key(8), "retry-active");
	}

	private static String key(int value) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) value);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
