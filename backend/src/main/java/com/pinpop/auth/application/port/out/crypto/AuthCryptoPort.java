package com.pinpop.auth.application.port.out.crypto;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.CanonicalAppleSubject;
import com.pinpop.auth.domain.model.CanonicalAuthSubject;
import com.pinpop.auth.domain.login.OAuthProvider;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.SubjectLookup;

/** Framework-independent cryptographic boundary for auth persistence. */
public interface AuthCryptoPort {

	IssuedCredential issueCredential(CredentialKind kind);

	List<KeyedDigest> credentialCandidates(CredentialKind kind, String wireValue);

	KeyedDigest bindingDigest(BindingKind kind, String value);

	List<KeyedDigest> bindingCandidates(BindingKind kind, String value);

	SubjectLookup subjectLookup(CanonicalKakaoSubject subject);

    default SubjectLookup subjectLookup(CanonicalAuthSubject subject) {
        return subject.provider() == OAuthProvider.KAKAO
                ? subjectLookup(new CanonicalKakaoSubject(subject.value()))
                : subjectLookup(new CanonicalAppleSubject(subject.value()));
    }

	default SubjectLookup subjectLookup(CanonicalAppleSubject subject) {
		throw new IllegalStateException("Apple subject lookup is unavailable");
	}

	EncryptedValue encrypt(EncryptionPurpose purpose, AeadContext context, byte[] plaintext);

	byte[] decrypt(EncryptionPurpose purpose, AeadContext context, EncryptedValue encryptedValue);

	byte[] subjectLookupSentinel();

	String activeKeyId(EncryptionPurpose purpose);

    default boolean supports(EncryptionPurpose purpose) { return purpose != EncryptionPurpose.APPLE_PROVIDER_TOKEN; }

	boolean constantTimeEquals(byte[] first, byte[] second);

	enum CredentialKind {
		ACCESS("pp_at_v1."),
		REFRESH("pp_rt_v1."),
		NATIVE_TICKET("pp_nt_v1."),
		SIGNUP_CONTINUATION("pp_sc_v1.");

		private final String prefix;

		CredentialKind(String prefix) {
			this.prefix = prefix;
		}

		public String prefix() {
			return this.prefix;
		}
	}

	enum EncryptionPurpose {
		LOGIN_ATTEMPT,
		PII,
		RETRY_ENVELOPE,
		APPLE_PROVIDER_TOKEN
	}

	/** Closed domains prevent one binding HMAC from being valid at another auth boundary. */
	enum BindingKind {
		LOGIN_BROWSER("login-browser-v1"),
		CSRF("csrf-v1"),
		RATE_LIMIT("rate-limit-v1"),
		REFRESH_REQUEST("refresh-request-v1");

		private final String domain;

		BindingKind(String domain) {
			this.domain = domain;
		}

		public String domain() {
			return this.domain;
		}
	}

	record AeadContext(String kind, String provider, String table, UUID rowId) {

		public AeadContext {
			if (kind == null || !kind.matches("^[a-z0-9-]{1,64}$")
					|| !("kakao".equals(provider) || "apple".equals(provider))
					|| table == null || !table.matches("^auth_[a-z0-9_]{1,63}$")
					|| rowId == null) {
				throw new IllegalArgumentException("invalid auth AEAD owner context");
			}
		}
	}

	record KeyedDigest(String keyId, byte[] digest) {

		public KeyedDigest {
			if (keyId == null || !keyId.matches("^[a-z0-9][a-z0-9_-]{0,31}$")
					|| digest == null || digest.length != 32) {
				throw new IllegalArgumentException("invalid keyed digest");
			}
			digest = Arrays.copyOf(digest, digest.length);
		}

		@Override
		public byte[] digest() {
			return Arrays.copyOf(this.digest, this.digest.length);
		}

		@Override
		public boolean equals(Object candidate) {
			return this == candidate || candidate instanceof KeyedDigest other
					&& this.keyId.equals(other.keyId) && Arrays.equals(this.digest, other.digest);
		}

		@Override
		public int hashCode() {
			return 31 * this.keyId.hashCode() + Arrays.hashCode(this.digest);
		}
	}

	record IssuedCredential(String wireValue, KeyedDigest digest) {

		public IssuedCredential {
			if (wireValue == null || digest == null) {
				throw new IllegalArgumentException("credential wire and digest are required");
			}
		}
	}
}
