package com.pinpop.auth.application.service.login;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;

import com.pinpop.auth.application.port.in.login.StartLoginUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.AuthorizationRequest;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.AttemptReservation;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewLoginAttempt;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.PolicyDescriptor;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.model.AuthChannel;

/** Creates one bounded, channel-bound OAuth attempt before any provider navigation. */
public final class LoginAttemptService implements StartLoginUseCase {

	private static final int GLOBAL_OUTSTANDING_LIMIT = 10_000;

	private static final int WEB_ROLLING_LIMIT = 3;

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthCryptoPort crypto;

	private final OAuthLoginProviderPort provider;

	private final LoginRuntimeConfiguration configuration;

	private final LoginServiceSupport support;

	private final SecureRandom random;

	public LoginAttemptService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthCryptoPort crypto,
			OAuthLoginProviderPort provider, LoginRuntimeConfiguration configuration) {
		this(transactions, persistence, crypto, provider, configuration,
				new SecureRandom());
	}

	LoginAttemptService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthCryptoPort crypto,
			OAuthLoginProviderPort provider, LoginRuntimeConfiguration configuration,
			SecureRandom random) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.crypto = crypto;
		this.provider = provider;
		this.configuration = configuration;
		this.support = new LoginServiceSupport(crypto, persistence);
		this.random = random;
	}

	@Override
	public LoginAttemptCreated start(StartLoginCommand command) {
        return startBound(command).created();
    }

    public BoundAttempt startBound(StartLoginCommand command) {
		if (command.channel() == Channel.NATIVE && !this.configuration.nativeEnabled()) {
			throw new AuthSessionException(Code.AUTH_CHANNEL_DISABLED);
		}
		UUID attemptId = UUID.randomUUID();
		String state = randomOpaque();
		String pkceVerifier = randomOpaque();
		String webBinding = command.channel() == Channel.WEB ? randomOpaque() : null;
		byte[] nativeChallenge;
		try {
			nativeChallenge = command.channel() == Channel.NATIVE
					? LoginProtocol.decodeOpaque32(command.nativeTicketChallenge()) : null;
		}
		catch (IllegalArgumentException malformed) {
			throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
		}
		PolicyDescriptor persistedPolicy = persistedPolicy();
		AuthChannel channel = command.channel() == Channel.WEB
				? AuthChannel.WEB : AuthChannel.NATIVE;
		String authorizationUrl = this.provider.authorizationUrl(channel, new AuthorizationRequest(
				state, LoginProtocol.pkceChallenge(pkceVerifier),
				providerPolicy()));
		NewLoginAttempt attempt = new NewLoginAttempt(
				attemptId,
				LoginProtocol.stateDigest(state),
				channel,
				LoginServiceSupport.wireValue(command.returnTarget()),
				this.support.encryptAttemptPkce(attemptId, pkceVerifier),
				webBinding == null ? null
						: this.crypto.bindingDigest(BindingKind.LOGIN_BROWSER, webBinding),
				command.csrfRateValue() == null ? null
						: this.crypto.bindingDigest(BindingKind.RATE_LIMIT,
								command.csrfRateValue()),
				nativeChallenge,
				persistedPolicy);
		return this.transactions.required(() -> {
			AttemptReservation reservation = this.persistence.reserveLoginAttempt(attempt,
					GLOBAL_OUTSTANDING_LIMIT, WEB_ROLLING_LIMIT);
			if (reservation != AttemptReservation.CREATED) {
				throw new AuthSessionException(Code.AUTH_RATE_LIMITED, reservation == AttemptReservation.WEB_ROLLING_LIMIT);
			}
			var persisted = this.persistence.findPendingLoginAttempt(attempt.stateDigest())
					.orElseThrow(() -> new IllegalStateException(
							"created login attempt is not readable"));
			return new BoundAttempt(state, new LoginAttemptCreated(authorizationUrl, persisted.expiresAt(), webBinding));
		});
	}

    public record BoundAttempt(String state, LoginAttemptCreated created) {
        @Override public String toString() { return "BoundAttempt[redacted]"; }
    }

	private PolicyDescriptor persistedPolicy() {
		return this.configuration.syncEnabled()
				? new PolicyDescriptor(this.configuration.termsVersion(),
						this.configuration.privacyVersion(), this.configuration.termsTag(),
						this.configuration.privacyTag())
				: PolicyDescriptor.absent();
	}

	private OAuthLoginProviderPort.PolicyDescriptor providerPolicy() {
		return this.configuration.syncEnabled()
				? new OAuthLoginProviderPort.PolicyDescriptor(
						this.configuration.termsVersion(),
						this.configuration.privacyVersion(),
						this.configuration.termsTag(),
						this.configuration.privacyTag())
				: new OAuthLoginProviderPort.PolicyDescriptor(null, null, null, null);
	}

	private String randomOpaque() {
		byte[] entropy = new byte[32];
		try {
			this.random.nextBytes(entropy);
			return LoginProtocol.opaque32(entropy);
		}
		finally {
			Arrays.fill(entropy, (byte) 0);
		}
	}
}
