package com.pinpop.auth.application.service.login;

import java.time.Duration;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import com.pinpop.auth.application.port.in.login.KakaoNativeLoginUseCase;
import com.pinpop.auth.application.port.in.login.LoginReturnTarget;
import com.pinpop.auth.application.port.in.login.StartLoginUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.login.OAuthProvider;
import com.pinpop.auth.domain.model.AuthChannel;

/** SDK proof and browser callback compete for the same real, verifier-bound attempt. */
public final class KakaoNativeLoginService implements KakaoNativeLoginUseCase {
    private final LoginAttemptService starts;
    private final KakaoLoginCompletionService completion;
    private final AuthTransactionPort transactions;
    private final AuthPersistencePort persistence;
    private final AuthCryptoPort crypto;
    private final OAuthLoginProviderPort provider;
    private final BooleanSupplier admission;

    public KakaoNativeLoginService(LoginAttemptService starts, KakaoLoginCompletionService completion,
            AuthTransactionPort transactions, AuthPersistencePort persistence, AuthCryptoPort crypto,
            OAuthLoginProviderPort provider, BooleanSupplier admission) {
        this.starts = starts; this.completion = completion; this.transactions = transactions;
        this.persistence = persistence; this.crypto = crypto; this.provider = provider; this.admission = admission;
    }

    @Override public Started start(String target, String challenge) {
        requireAdmission();
        if (!("map".equals(target) || "archive".equals(target) || "me".equals(target))
                || !LoginProtocol.canonicalOpaque32(challenge)) throw failure(Code.AUTH_REQUEST_INVALID);
        var attempt = this.starts.startBound(new StartLoginUseCase.StartLoginCommand(
                StartLoginUseCase.Channel.NATIVE, LoginReturnTarget.valueOf(target.toUpperCase(Locale.ROOT)), null, challenge));
        return new Started(attempt.state(), attempt.created().authorizationUrl(), attempt.created().expiresAt());
    }

    @Override public Completed complete(Complete command) {
        requireAdmission();
        if (command == null || !LoginProtocol.canonicalOpaque32(command.state())) throw failure(Code.AUTH_LOGIN_STATE_INVALID);
        if (!LoginProtocol.canonicalOpaque32(command.verifier())) throw failure(Code.AUTH_LOGIN_BINDING_INVALID);
        if (command.accessToken() == null || !command.accessToken().matches("^[\\x21-\\x7e]{1,2048}$"))
            throw failure(Code.AUTH_REQUEST_INVALID);
        byte[] digest = LoginProtocol.stateDigest(command.state());
        var attempt = this.transactions.required(() -> {
            var pending = this.persistence.findPendingLoginAttempt(digest)
                    .filter(value -> value.provider() == OAuthProvider.KAKAO && value.channel() == AuthChannel.NATIVE)
                    .orElseThrow(() -> failure(Code.AUTH_LOGIN_STATE_INVALID));
            byte[] challenge = LoginProtocol.verifierChallenge(command.verifier());
            if (!this.crypto.constantTimeEquals(pending.nativeTicketChallenge(), challenge))
                throw failure(Code.AUTH_LOGIN_BINDING_INVALID);
            return this.persistence.claimKakaoNativeProofAttempt(digest, challenge)
                    .orElseThrow(() -> failure(Code.AUTH_LOGIN_STATE_INVALID));
        });
        var result = this.completion.complete(attempt,
                () -> this.provider.verifyNativeAccessToken(command.accessToken(), Duration.ofSeconds(9)));
        return switch (result.outcome()) {
            case MEMBERSHIP_TICKET, SIGNUP_POLICY_REQUIRED -> new Completed(
                    result.outcome() == com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase.Outcome.MEMBERSHIP_TICKET,
                    result.ticket(), result.ticketExpiresAt(), LoginServiceSupport.wireValue(result.returnTarget()));
            case DELETION_PENDING -> throw failure(Code.AUTH_ACCOUNT_DELETION_PENDING);
            case RETRYABLE_ERROR -> throw failure(Code.AUTH_PROVIDER_UNAVAILABLE);
            default -> throw failure(Code.AUTH_LOGIN_STATE_INVALID);
        };
    }

    private void requireAdmission() { if (!this.admission.getAsBoolean()) throw failure(Code.AUTH_DISABLED); }
    private static AuthSessionException failure(Code code) { return new AuthSessionException(code); }
}
