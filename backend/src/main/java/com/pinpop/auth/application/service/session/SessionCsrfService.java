package com.pinpop.auth.application.service.session;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.RebindCsrfUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.CredentialStatus;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.RefreshCredential;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthSessionStatus;

/** Valid-refresh-only Web CSRF recovery that does not extend or consume the session. */
public final class SessionCsrfService implements RebindCsrfUseCase {

	private static final byte[] REBIND_DERIVATION_DOMAIN =
			"pinpop-csrf-rebind-token-v1".getBytes(StandardCharsets.US_ASCII);

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthSessionPersistencePort sessions;

	private final AuthCryptoPort crypto;

	public SessionCsrfService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			AuthCryptoPort crypto) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.sessions = sessions;
		this.crypto = crypto;
	}

	@Override
	public CsrfGrant rebind(String refreshToken) {
		List<KeyedDigest> candidates;
		try {
			candidates = this.crypto.credentialCandidates(CredentialKind.REFRESH, refreshToken);
		}
		catch (IllegalArgumentException failure) {
			throw new AuthSessionException(Code.AUTH_REFRESH_INVALID);
		}
		RefreshCredential discovered = this.sessions.findRefreshCredential(candidates)
				.orElseThrow(() -> new AuthSessionException(Code.AUTH_REFRESH_INVALID));
		return this.transactions.required(() -> {
			RefreshCredential current = this.sessions.lockRefreshCredential(discovered.id())
					.orElseThrow(() -> new AuthSessionException(Code.AUTH_REFRESH_INVALID));
			if (!matchesStored(current.credential(), candidates)) {
				throw new AuthSessionException(Code.AUTH_REFRESH_INVALID);
			}
			if (current.withdrawalPending()) {
				throw new AuthSessionException(Code.AUTH_ACCOUNT_DELETION_PENDING);
			}
			Instant now = this.persistence.databaseNow();
			if (current.channel() != AuthChannel.WEB
					|| current.accountStatus() != AuthAccountStatus.ACTIVE
					|| current.sessionStatus() != AuthSessionStatus.ACTIVE
					|| current.credentialStatus() != CredentialStatus.ACTIVE
					|| !current.expiresAt().isAfter(now)
					|| !current.idleExpiresAt().isAfter(now)
					|| !current.absoluteExpiresAt().isAfter(now)) {
				throw new AuthSessionException(Code.AUTH_REFRESH_INVALID);
			}
			String csrf = stableCsrf(refreshToken);
			if (!this.sessions.rotateSessionCsrfBinding(current.sessionId(), current.id(),
					this.crypto.bindingDigest(BindingKind.CSRF, csrf), now)) {
				throw new AuthSessionException(Code.AUTH_INTERNAL_RETRYABLE);
			}
			return new CsrfGrant(csrf, now, current.absoluteExpiresAt());
		});
	}

	private static String stableCsrf(String refreshToken) {
		byte[] entropy = null;
		byte[] output = null;
		try {
			entropy = Base64.getUrlDecoder().decode(
					refreshToken.substring(CredentialKind.REFRESH.prefix().length()));
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(entropy, "HmacSHA256"));
			output = mac.doFinal(REBIND_DERIVATION_DOMAIN);
			return Base64.getUrlEncoder().withoutPadding().encodeToString(output);
		}
		catch (GeneralSecurityException | IllegalArgumentException failure) {
			throw new AuthSessionException(Code.AUTH_INTERNAL_RETRYABLE);
		}
		finally {
			if (entropy != null) {
				Arrays.fill(entropy, (byte) 0);
			}
			if (output != null) {
				Arrays.fill(output, (byte) 0);
			}
		}
	}

	private boolean matchesStored(KeyedDigest stored, List<KeyedDigest> candidates) {
		boolean matches = false;
		for (KeyedDigest candidate : candidates) {
			matches |= stored != null && stored.keyId().equals(candidate.keyId())
					& this.crypto.constantTimeEquals(stored.digest(), candidate.digest());
		}
		return matches;
	}

}
