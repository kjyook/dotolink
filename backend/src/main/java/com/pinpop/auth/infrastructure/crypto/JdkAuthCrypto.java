package com.pinpop.auth.infrastructure.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.CanonicalAppleSubject;
import com.pinpop.auth.domain.login.OAuthProvider;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.SubjectLookup;

/** JDK-only implementation of the six separated auth cryptographic purposes. */
public final class JdkAuthCrypto implements AuthCryptoPort {

	private static final byte[] SUBJECT_SENTINEL =
			"pinpop-auth-subject-lookup-sentinel-v1".getBytes(StandardCharsets.UTF_8);

	private static final String SUBJECT_PREFIX = "pinpop-auth-subject-v1\0kakao\0";

	private static final String CREDENTIAL_PREFIX = "pinpop-auth-credential-v1\0";

	private static final String BINDING_PREFIX = "pinpop-auth-binding-v1\0";

	private static final String REFRESH_REQUEST_PREFIX = "pinpop-refresh-request-v1\0";

	private static final String AEAD_PREFIX = "pinpop-auth-aead-v1\0";

	private final SecureRandom random;

	private final SecretKeyring credentialKeys;

	private final SecretKeyring bindingKeys;

	private final byte[] subjectLookupKey;

	private final SecretKeyring loginAttemptKeys;

	private final SecretKeyring piiKeys;

	private final SecretKeyring retryEnvelopeKeys;

	private final SecretKeyring appleProviderTokenKeys;

    public static void validateAppleTokenKeyring(String keys, String activeKid) {
        SecretKeyring.parse(keys, activeKid);
    }

	public JdkAuthCrypto(Configuration configuration) {
		this(configuration, new SecureRandom());
	}

	JdkAuthCrypto(Configuration configuration, SecureRandom random) {
		this.random = random;
		this.credentialKeys = SecretKeyring.parse(
				configuration.credentialKeys(), configuration.credentialActiveKeyId());
		this.bindingKeys = SecretKeyring.parse(
				configuration.bindingKeys(), configuration.bindingActiveKeyId());
		this.loginAttemptKeys = SecretKeyring.parse(
				configuration.loginAttemptKeys(), configuration.loginAttemptActiveKeyId());
		this.piiKeys = SecretKeyring.parse(configuration.piiKeys(), configuration.piiActiveKeyId());
		this.retryEnvelopeKeys = SecretKeyring.parse(
				configuration.retryEnvelopeKeys(), configuration.retryEnvelopeActiveKeyId());
		boolean appleKeysAbsent = configuration.appleProviderTokenKeys() == null
                || configuration.appleProviderTokenKeys().isEmpty();
        boolean appleKidAbsent = configuration.appleProviderTokenActiveKeyId() == null
                || configuration.appleProviderTokenActiveKeyId().isEmpty();
        if (appleKeysAbsent != appleKidAbsent) {
            throw new IllegalArgumentException("Apple token keyring inputs must be supplied together");
        }
        this.appleProviderTokenKeys = appleKeysAbsent ? null : SecretKeyring.parse(
                configuration.appleProviderTokenKeys(), configuration.appleProviderTokenActiveKeyId());
		this.subjectLookupKey = decodeSubjectKey(configuration.subjectLookupKey());
		requirePurposeSeparation();
	}

	@Override
	public IssuedCredential issueCredential(CredentialKind kind) {
		if (kind == null) {
			throw new IllegalArgumentException("credential kind is required");
		}
		byte[] entropy = new byte[32];
		this.random.nextBytes(entropy);
		String wire = kind.prefix() + Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
		byte[] digest = hmac(this.credentialKeys.activeKey(), credentialInput(kind, wire));
		return new IssuedCredential(wire,
				new KeyedDigest(this.credentialKeys.activeKeyId(), digest));
	}

	@Override
	public List<KeyedDigest> credentialCandidates(CredentialKind kind, String wireValue) {
		validateCredential(kind, wireValue);
		byte[] input = credentialInput(kind, wireValue);
		List<KeyedDigest> candidates = new ArrayList<>();
		for (var key : this.credentialKeys.entries()) {
			candidates.add(new KeyedDigest(key.getKey(), hmac(key.getValue(), input)));
		}
		return List.copyOf(candidates);
	}

	@Override
	public KeyedDigest bindingDigest(BindingKind kind, String value) {
		byte[] input = bindingInput(kind, value);
		return new KeyedDigest(this.bindingKeys.activeKeyId(),
				hmac(this.bindingKeys.activeKey(), input));
	}

	@Override
	public List<KeyedDigest> bindingCandidates(BindingKind kind, String value) {
		byte[] input = bindingInput(kind, value);
		List<KeyedDigest> candidates = new ArrayList<>();
		for (var key : this.bindingKeys.entries()) {
			candidates.add(new KeyedDigest(key.getKey(), hmac(key.getValue(), input)));
		}
		return List.copyOf(candidates);
	}

	@Override
	public SubjectLookup subjectLookup(CanonicalKakaoSubject subject) {
		byte[] input = (SUBJECT_PREFIX + subject.value()).getBytes(StandardCharsets.UTF_8);
		return new SubjectLookup(SubjectLookup.KEY_ID, hmac(this.subjectLookupKey, input));
	}

	@Override
    public SubjectLookup subjectLookup(CanonicalAppleSubject subject) {
        byte[] input = ("pinpop-auth-subject-v1\0apple\0" + subject.value()).getBytes(StandardCharsets.UTF_8);
        return new SubjectLookup(SubjectLookup.KEY_ID, hmac(this.subjectLookupKey, input), OAuthProvider.APPLE);
    }

	@Override
	public EncryptedValue encrypt(EncryptionPurpose purpose, AeadContext context, byte[] plaintext) {
		if (plaintext == null) {
			throw new IllegalArgumentException("plaintext is required");
		}
		SecretKeyring keyring = keyring(purpose);
		byte[] nonce = new byte[12];
		this.random.nextBytes(nonce);
		return new EncryptedValue(keyring.activeKeyId(), nonce,
				crypt(Cipher.ENCRYPT_MODE, keyring.activeKey(), nonce, aad(context), plaintext));
	}

	@Override
	public byte[] decrypt(EncryptionPurpose purpose, AeadContext context,
			EncryptedValue encryptedValue) {
		SecretKeyring keyring = keyring(purpose);
		return crypt(Cipher.DECRYPT_MODE, keyring.require(encryptedValue.keyId()),
				encryptedValue.nonce(), aad(context), encryptedValue.ciphertext());
	}

	@Override
	public byte[] subjectLookupSentinel() {
		return hmac(this.subjectLookupKey, SUBJECT_SENTINEL);
	}

    @Override
    public boolean supports(EncryptionPurpose purpose) {
        return purpose != EncryptionPurpose.APPLE_PROVIDER_TOKEN || this.appleProviderTokenKeys != null;
    }

	@Override
	public String activeKeyId(EncryptionPurpose purpose) {
		return keyring(purpose).activeKeyId();
	}

	@Override
	public boolean constantTimeEquals(byte[] first, byte[] second) {
		return first != null && second != null && MessageDigest.isEqual(first, second);
	}

	private void requirePurposeSeparation() {
		Set<String> seen = new HashSet<>();
		for (String key : this.credentialKeys.canonicalKeys()) {
			requireUnique(seen, key);
		}
		for (String key : this.bindingKeys.canonicalKeys()) {
			requireUnique(seen, key);
		}
		requireUnique(seen,
				Base64.getUrlEncoder().withoutPadding().encodeToString(this.subjectLookupKey));
		for (String key : this.loginAttemptKeys.canonicalKeys()) {
			requireUnique(seen, key);
		}
		for (String key : this.piiKeys.canonicalKeys()) {
			requireUnique(seen, key);
		}
		for (String key : this.retryEnvelopeKeys.canonicalKeys()) {
			requireUnique(seen, key);
		}
        if (this.appleProviderTokenKeys != null) {
            for (String key : this.appleProviderTokenKeys.canonicalKeys()) requireUnique(seen, key);
        }
	}

	private static void requireUnique(Set<String> seen, String key) {
		if (!seen.add(key)) {
			throw new IllegalArgumentException("auth key material cannot be reused across purposes");
		}
	}

	private SecretKeyring keyring(EncryptionPurpose purpose) {
		return switch (purpose) {
			case LOGIN_ATTEMPT -> this.loginAttemptKeys;
			case PII -> this.piiKeys;
			case RETRY_ENVELOPE -> this.retryEnvelopeKeys;
            case APPLE_PROVIDER_TOKEN -> {
                if (this.appleProviderTokenKeys == null) throw new IllegalStateException("Apple token keyring is unavailable");
                yield this.appleProviderTokenKeys;
            }
		};
	}

	private static byte[] credentialInput(CredentialKind kind, String wire) {
		if (kind == null) {
			throw new IllegalArgumentException("credential kind is required");
		}
		return (CREDENTIAL_PREFIX + kind.name().toLowerCase(Locale.ROOT) + "\0" + wire)
				.getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] bindingInput(BindingKind kind, String value) {
		if (kind == null || value == null || value.isEmpty()) {
			throw new IllegalArgumentException("invalid binding HMAC input");
		}
		String prefix = kind == BindingKind.REFRESH_REQUEST
				? REFRESH_REQUEST_PREFIX
				: BINDING_PREFIX + kind.domain() + "\0";
		return (prefix + value)
				.getBytes(StandardCharsets.UTF_8);
	}

	private static void validateCredential(CredentialKind kind, String wire) {
		if (kind == null || wire == null || !wire.startsWith(kind.prefix())
				|| wire.length() != kind.prefix().length() + 43) {
			throw new IllegalArgumentException("invalid opaque credential");
		}
		String encoded = wire.substring(kind.prefix().length());
		try {
			byte[] bytes = Base64.getUrlDecoder().decode(encoded);
			if (bytes.length != 32
					|| !Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(encoded)) {
				throw new IllegalArgumentException("invalid opaque credential");
			}
		}
		catch (IllegalArgumentException failure) {
			throw new IllegalArgumentException("invalid opaque credential", failure);
		}
	}

	private static byte[] aad(AeadContext context) {
		return (AEAD_PREFIX + context.kind() + "\0" + context.provider() + "\0"
				+ context.table() + "\0" + context.rowId()).getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] hmac(byte[] key, byte[] input) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key, "HmacSHA256"));
			return mac.doFinal(input);
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("required HMAC-SHA-256 is unavailable", failure);
		}
	}

	private static byte[] crypt(int mode, byte[] key, byte[] nonce, byte[] aad, byte[] input) {
		try {
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
			cipher.updateAAD(aad);
			return cipher.doFinal(input);
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("auth ciphertext failed closed", failure);
		}
	}

	private static byte[] decodeSubjectKey(String encoded) {
		if (encoded == null || !encoded.matches("^[A-Za-z0-9_-]{43}$")) {
			throw new IllegalArgumentException("invalid subject lookup key");
		}
		byte[] decoded;
		try {
			decoded = Base64.getUrlDecoder().decode(encoded);
		}
		catch (IllegalArgumentException failure) {
			throw new IllegalArgumentException("invalid subject lookup key", failure);
		}
		if (decoded.length != 32
				|| !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(encoded)) {
			throw new IllegalArgumentException("subject lookup key must be canonical 32-byte base64url");
		}
		return decoded;
	}

	public record Configuration(
			String credentialKeys,
			String credentialActiveKeyId,
			String bindingKeys,
			String bindingActiveKeyId,
			String subjectLookupKey,
			String loginAttemptKeys,
			String loginAttemptActiveKeyId,
			String piiKeys,
			String piiActiveKeyId,
			String retryEnvelopeKeys,
			String retryEnvelopeActiveKeyId,
            String appleProviderTokenKeys,
            String appleProviderTokenActiveKeyId
	) {
        public Configuration(String credentialKeys, String credentialActiveKeyId,
                String bindingKeys, String bindingActiveKeyId, String subjectLookupKey,
                String loginAttemptKeys, String loginAttemptActiveKeyId, String piiKeys,
                String piiActiveKeyId, String retryEnvelopeKeys, String retryEnvelopeActiveKeyId) {
            this(credentialKeys, credentialActiveKeyId, bindingKeys, bindingActiveKeyId,
                    subjectLookupKey, loginAttemptKeys, loginAttemptActiveKeyId, piiKeys,
                    piiActiveKeyId, retryEnvelopeKeys, retryEnvelopeActiveKeyId, "", "");
        }

        @Override
        public String toString() { return "AuthCryptoConfiguration[redacted]"; }
	}
}
