package com.pinpop.auth.application.service.login;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.login.LoginReturnTarget;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.NativeTokens;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase.SessionGrant;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.IdentityLookup;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.login.OAuthProvider;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.CanonicalAuthSubject;
import java.util.Objects;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.session.SessionBundle;
import com.pinpop.auth.domain.session.SessionBundleCodec;

final class LoginServiceSupport {

	private static final String HANDOFF_NICKNAME_KIND = "profile-nickname-v1";

	private final AuthCryptoPort crypto;

	private final AuthPersistencePort persistence;

	private final SessionBundleCodec bundles = new SessionBundleCodec();

	LoginServiceSupport(AuthCryptoPort crypto, AuthPersistencePort persistence) {
		this.crypto = crypto;
		this.persistence = persistence;
	}

	EncryptedValue encryptAttemptPkce(UUID attemptId, String verifier) {
		return encrypt(EncryptionPurpose.LOGIN_ATTEMPT, "oauth-pkce",
				"auth_login_attempts", attemptId, verifier);
	}

	String decryptAttemptPkce(UUID attemptId, EncryptedValue value) {
		return decryptText(EncryptionPurpose.LOGIN_ATTEMPT, "oauth-pkce",
				"auth_login_attempts", attemptId, value);
	}


    SealedIdentity sealIdentity(UUID identityId, UUID profileId, CanonicalKakaoSubject subject, String email, String nickname) {
        return sealIdentity(identityId, profileId, new CanonicalAuthSubject(OAuthProvider.KAKAO, subject.value()), email, nickname);
    }

    SealedIdentity sealIdentity(UUID identityId, UUID profileId, CanonicalAuthSubject subject, String email, String nickname) {
        return new SealedIdentity(encrypt(EncryptionPurpose.PII, "provider-subject", "auth_oauth_identities", identityId, subject.value(), subject.provider()),
                sealProfile("auth_user_profiles", profileId, email, nickname, subject.provider(), "profile-name"));
    }

    SealedIdentity sealHandoff(String table, UUID rowId, CanonicalKakaoSubject subject, String email, String nickname) {
        return sealHandoff(table, rowId, new CanonicalAuthSubject(OAuthProvider.KAKAO, subject.value()), email, nickname);
    }

    SealedIdentity sealHandoff(String table, UUID rowId, CanonicalAuthSubject subject, String email, String nickname) {
        return new SealedIdentity(encrypt(EncryptionPurpose.PII, "provider-subject", table, rowId, subject.value(), subject.provider()),
                sealProfile(table, rowId, email, nickname, subject.provider(), HANDOFF_NICKNAME_KIND));
    }

    private EncryptedProfile sealProfile(String table, UUID rowId, String email, String nickname, OAuthProvider provider, String nameKind) {
        return new EncryptedProfile(email == null ? null : encrypt(EncryptionPurpose.PII, "profile-email", table, rowId, email, provider),
                nickname == null ? null : encrypt(EncryptionPurpose.PII, nameKind, table, rowId, nickname, provider), provider);
    }

    PlainIdentity openHandoff(String table, UUID rowId, EncryptedValue subject, EncryptedProfile profile) {
        try {
            OAuthProvider provider = profile.provider();
            String rawSubject = decryptText(EncryptionPurpose.PII, "provider-subject", table, rowId, subject, provider);
            return new PlainIdentity(new CanonicalAuthSubject(provider, rawSubject),
                    profile.email() == null ? null : decryptText(EncryptionPurpose.PII, "profile-email", table, rowId, profile.email(), provider),
                    profile.name() == null ? null : decryptText(EncryptionPurpose.PII, HANDOFF_NICKNAME_KIND, table, rowId, profile.name(), provider));
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException failure) {
            // No legacy-name fallback for Kakao pending handoffs.
            throw new InvalidHandoffException();
        }
    }

    void refreshPersistedIdentity(IdentityLookup identity, CanonicalKakaoSubject subject, String email, String nickname, Instant now) {
        refreshPersistedIdentity(identity, new CanonicalAuthSubject(OAuthProvider.KAKAO, subject.value()), email, nickname, now);
    }

    void refreshPersistedIdentity(IdentityLookup identity, CanonicalAuthSubject subject, String email, String nickname, Instant now) {
        OAuthProvider provider = subject.provider();
        if (identity.encryptedProfile().provider() != provider) throw new IllegalStateException("identity provider mismatch");
        String storedSubject = decryptText(EncryptionPurpose.PII, "provider-subject", "auth_oauth_identities", identity.identityId(), identity.encryptedSubject(), provider);
        if (!storedSubject.equals(subject.value())) throw new IllegalStateException("subject lookup resolved mismatched ciphertext");
        if (stale(identity.encryptedSubject())) {
            var replacement = encrypt(EncryptionPurpose.PII, "provider-subject", "auth_oauth_identities", identity.identityId(), subject.value(), provider);
            if (!this.persistence.replaceIdentityCiphertext(identity.identityId(), identity.encryptedSubject(), replacement)) {
                throw new IllegalStateException("identity re-encryption lost its row lock");
            }
        }
        var profile = identity.encryptedProfile();
        String storedEmail = profile.email() == null ? null : decryptText(EncryptionPurpose.PII, "profile-email", "auth_user_profiles", identity.profileId(), profile.email(), provider);
        String storedName = profile.name() == null ? null : decryptText(EncryptionPurpose.PII, "profile-name", "auth_user_profiles", identity.profileId(), profile.name(), provider);
        String nextEmail = provider == OAuthProvider.APPLE && email == null ? storedEmail : email;
        boolean changed = !Objects.equals(storedEmail, nextEmail) || !Objects.equals(storedName, nickname);
        if (changed || stale(profile.email()) || stale(profile.name())) {
            var replacement = sealProfile("auth_user_profiles", identity.profileId(), nextEmail, nickname, provider, "profile-name");
            if (!this.persistence.replaceProfile(identity.profileId(), profile, identity.profileUpdatedAt(), replacement, changed ? now : identity.profileUpdatedAt())) {
                throw new IllegalStateException("profile rewrite lost its row lock");
            }
        }
    }

    private boolean stale(EncryptedValue value) {
        return value != null && !value.keyId().equals(this.crypto.activeKeyId(EncryptionPurpose.PII));
    }

    EncryptedValue sealAppleToken(String table, UUID rowId, String token) {
        if (token == null || !token.matches("^[\\x21-\\x7e]{1,8192}$")) throw new IllegalStateException("invalid Apple token");
        return encrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, "apple-refresh-token-v1", table, rowId, token, OAuthProvider.APPLE);
    }

    void moveSignupAppleToken(UUID continuationId, UUID identityId, Instant authenticatedAt, boolean newIdentity) {
        var token = this.persistence.lockAppleContinuationToken(continuationId);
        if (token == null) throw new IllegalStateException("Apple signup token is missing");
        String value = decryptText(EncryptionPurpose.APPLE_PROVIDER_TOKEN, "apple-refresh-token-v1", "auth_signup_continuations", continuationId, token, OAuthProvider.APPLE);
        var moved = sealAppleToken("auth_oauth_identities", identityId, value);
        if (newIdentity) this.persistence.replaceAppleIdentityToken(identityId, moved, UUID.randomUUID(), authenticatedAt);
        else this.persistence.replaceAppleIdentityTokenFromSignup(identityId, moved, UUID.randomUUID(), authenticatedAt);
    }

	EncryptedValue sealNativeResponse(String kind, String table, UUID rowId,
			SessionGrant grant) {
        return sealNativeResponse(kind, table, rowId, grant, OAuthProvider.KAKAO);
    }

    EncryptedValue sealNativeResponse(String kind, String table, UUID rowId, SessionGrant grant, OAuthProvider provider) {
		SessionBundle bundle = new SessionBundle(SessionBundle.Channel.NATIVE,
				grant.accessToken(), grant.accessExpiresAt(), grant.refreshToken(),
				grant.refreshIdleExpiresAt(), grant.sessionAbsoluteExpiresAt(),
				grant.policyAcceptanceRequired());
		byte[] encoded = this.bundles.encode(bundle);
		try {
			return this.crypto.encrypt(EncryptionPurpose.RETRY_ENVELOPE,
					context(kind, table, rowId, provider), encoded);
		}
		finally {
			Arrays.fill(encoded, (byte) 0);
		}
	}

	NativeTokens openNativeResponse(String kind, String table, UUID rowId,
			EncryptedValue sealed) {
        return openNativeResponse(kind, table, rowId, sealed, OAuthProvider.KAKAO);
    }

    NativeTokens openNativeResponse(String kind, String table, UUID rowId, EncryptedValue sealed, OAuthProvider provider) {
		byte[] encoded = this.crypto.decrypt(EncryptionPurpose.RETRY_ENVELOPE,
				context(kind, table, rowId, provider), sealed);
		try {
			SessionBundle bundle = this.bundles.decode(encoded);
			if (bundle.channel() != SessionBundle.Channel.NATIVE) {
				throw new IllegalStateException("sealed response has the wrong channel");
			}
			return new NativeTokens(bundle.accessToken(), bundle.accessExpiresAt(),
					bundle.refreshToken(), bundle.refreshIdleExpiresAt(),
					bundle.sessionAbsoluteExpiresAt());
		}
		finally {
			Arrays.fill(encoded, (byte) 0);
		}
	}

	EncryptedValue sealBytes(String kind, String table, UUID rowId, byte[] bytes) {
		return this.crypto.encrypt(EncryptionPurpose.RETRY_ENVELOPE,
				context(kind, table, rowId), bytes);
	}

	byte[] openBytes(String kind, String table, UUID rowId, EncryptedValue value) {
		return this.crypto.decrypt(EncryptionPurpose.RETRY_ENVELOPE,
				context(kind, table, rowId), value);
	}

	boolean credentialMatches(KeyedDigest stored, List<KeyedDigest> candidates) {
		boolean matched = false;
		if (stored == null) {
			return false;
		}
		for (KeyedDigest candidate : candidates) {
			boolean sameKey = stored.keyId().equals(candidate.keyId());
			boolean sameDigest = this.crypto.constantTimeEquals(stored.digest(),
					candidate.digest());
			matched |= sameKey && sameDigest;
		}
		return matched;
	}

	boolean verifierMatches(byte[] storedChallenge, String verifier) {
		if (!LoginProtocol.canonicalOpaque32(verifier) || storedChallenge == null) {
			return false;
		}
		return this.crypto.constantTimeEquals(storedChallenge,
				LoginProtocol.verifierChallenge(verifier));
	}

	static String wireValue(LoginReturnTarget target) {
		return switch (target) {
			case MAP -> "map";
			case ARCHIVE -> "archive";
			case ME -> "me";
		};
	}

	static LoginReturnTarget returnTarget(String value) {
		return switch (value) {
			case "map" -> LoginReturnTarget.MAP;
			case "archive" -> LoginReturnTarget.ARCHIVE;
			case "me" -> LoginReturnTarget.ME;
			default -> throw new IllegalStateException("persisted login return target is invalid");
		};
	}

	private EncryptedValue encrypt(EncryptionPurpose purpose, String kind, String table,
			UUID rowId, String plaintext) {
        return encrypt(purpose, kind, table, rowId, plaintext, OAuthProvider.KAKAO);
    }

    private EncryptedValue encrypt(EncryptionPurpose purpose, String kind, String table, UUID rowId, String plaintext, OAuthProvider provider) {
		byte[] bytes = plaintext.getBytes(StandardCharsets.UTF_8);
		try {
			return this.crypto.encrypt(purpose, context(kind, table, rowId, provider), bytes);
		}
		finally {
			Arrays.fill(bytes, (byte) 0);
		}
	}

	private String decryptText(EncryptionPurpose purpose, String kind, String table,
			UUID rowId, EncryptedValue value) {
        return decryptText(purpose, kind, table, rowId, value, OAuthProvider.KAKAO);
    }

    private String decryptText(EncryptionPurpose purpose, String kind, String table, UUID rowId, EncryptedValue value, OAuthProvider provider) {
		byte[] bytes = this.crypto.decrypt(purpose, context(kind, table, rowId, provider), value);
		try {
			return new String(bytes, StandardCharsets.UTF_8);
		}
		finally {
			Arrays.fill(bytes, (byte) 0);
		}
	}

	private static AeadContext context(String kind, String table, UUID rowId) {
        return context(kind, table, rowId, OAuthProvider.KAKAO);
    }

    private static AeadContext context(String kind, String table, UUID rowId, OAuthProvider provider) {
        return new AeadContext(kind, provider.wireValue(), table, rowId);
	}

	record SealedIdentity(EncryptedValue subject, EncryptedProfile profile) {
	}

	record PlainIdentity(CanonicalAuthSubject subject, String email, String nickname) {
	}

	static final class InvalidHandoffException extends RuntimeException {
		private InvalidHandoffException() {
			// Deliberately omit the crypto exception and any sealed or decrypted values.
			super("invalid login handoff");
		}
	}
}
