package com.pinpop.auth.application.service.login;

import java.time.Duration;
import java.util.List;

import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.LoginAttempt;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.model.AuthChannel;

/** Claims one callback, performs provider I/O outside PostgreSQL and finalizes under subject lock. */
public final class LoginCallbackService implements CompleteLoginCallbackUseCase {

	private static final Duration PROVIDER_PHASE_BUDGET = Duration.ofSeconds(9);

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthCryptoPort crypto;

	private final OAuthLoginProviderPort provider;

	private final LoginServiceSupport support;

    private final KakaoLoginCompletionService completion;

	public LoginCallbackService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthCryptoPort crypto,
			OAuthLoginProviderPort provider, IssueSessionUseCase sessions,
			LoginRuntimeConfiguration configuration) {
		this(transactions, persistence, crypto, provider, sessions, configuration,
				LoginObservationRecorder.NOOP);
	}

	public LoginCallbackService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthCryptoPort crypto,
			OAuthLoginProviderPort provider, IssueSessionUseCase sessions,
			LoginRuntimeConfiguration configuration, AuthObservationPort observations) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.crypto = crypto;
		this.provider = provider;
		this.support = new LoginServiceSupport(crypto, persistence);
        this.completion = new KakaoLoginCompletionService(transactions, persistence, crypto, sessions, configuration, observations);
	}

	@Override
	public Channel channelForState(String state) {
		byte[] digest = stateDigest(state);
		return this.persistence.findPendingLoginAttempt(digest)
				.filter(pending -> pending.provider() == com.pinpop.auth.domain.login.OAuthProvider.KAKAO)
                .map(pending -> channel(pending.channel()))
				.orElseThrow(() -> failure(Code.AUTH_LOGIN_STATE_INVALID));
	}

	@Override
	public CallbackResult complete(CallbackCommand command) {
		if (command.providerError() != null
				&& !command.providerError().matches("^[a-z_]{1,64}$")) {
			throw failure(Code.AUTH_LOGIN_STATE_INVALID);
		}
		byte[] digest = stateDigest(command.state());
		LoginAttempt attempt = claim(digest, command.webLoginBinding());
        if (command.providerError() != null) return this.completion.completeError(attempt, command.providerError());
		String pkce;
		try {
			pkce = this.support.decryptAttemptPkce(attempt.id(), attempt.pkceVerifier());
		}
        catch (RuntimeException failure) {
            return this.completion.failed(attempt);
        }
        return this.completion.complete(attempt, () -> this.provider.exchangeAndReadProfile(
                attempt.channel(), command.code(), pkce, PROVIDER_PHASE_BUDGET));
    }

	private LoginAttempt claim(byte[] digest, String webBinding) {
		return this.transactions.required(() -> {
			var pending = this.persistence.findPendingLoginAttempt(digest)
					.orElseThrow(() -> failure(Code.AUTH_LOGIN_STATE_INVALID));
			if (pending.provider() != com.pinpop.auth.domain.login.OAuthProvider.KAKAO) throw failure(Code.AUTH_LOGIN_STATE_INVALID);
            if (pending.channel() == AuthChannel.WEB) {
				if (!LoginProtocol.canonicalOpaque32(webBinding)) {
					throw failure(Code.AUTH_LOGIN_BINDING_INVALID);
				}
				List<AuthCryptoPort.KeyedDigest> candidates = this.crypto.bindingCandidates(
						BindingKind.LOGIN_BROWSER, webBinding);
				return this.persistence.claimWebLoginAttempt(digest, candidates)
						.orElseThrow(() -> claimFailure(digest));
			}
			return this.persistence.claimNativeLoginAttempt(digest)
					.orElseThrow(() -> failure(Code.AUTH_LOGIN_STATE_INVALID));
		});
	}

	private AuthSessionException claimFailure(byte[] digest) {
		return failure(this.persistence.findPendingLoginAttempt(digest).isPresent()
				? Code.AUTH_LOGIN_BINDING_INVALID : Code.AUTH_LOGIN_STATE_INVALID);
	}

	private static Channel channel(AuthChannel channel) {
		return channel == AuthChannel.WEB ? Channel.WEB : Channel.NATIVE;
	}

	private static byte[] stateDigest(String state) {
		try {
			return LoginProtocol.stateDigest(state);
		}
		catch (IllegalArgumentException failure) {
			throw failure(Code.AUTH_LOGIN_STATE_INVALID);
		}
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

}
