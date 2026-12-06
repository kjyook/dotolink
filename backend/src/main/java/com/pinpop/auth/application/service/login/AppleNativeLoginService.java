package com.pinpop.auth.application.service.login;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.*;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import java.util.function.BooleanSupplier;
import com.pinpop.auth.application.port.in.login.AppleNativeLoginUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.oauth.AppleLoginProviderPort;
import com.pinpop.auth.application.port.out.oauth.AppleLoginProviderPort.VerifiedLogin;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.*;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.login.OAuthProvider;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.CanonicalAuthSubject;

/** Code exchange occurs between two short transactions; only the final transaction owns issuance. */
public final class AppleNativeLoginService implements AppleNativeLoginUseCase {
    private final AuthTransactionPort transactions;
    private final AuthPersistencePort persistence;
    private final AuthCryptoPort crypto;
    private final AppleLoginProviderPort provider;
    private final BooleanSupplier admission;
    private final LoginServiceSupport support;
    private final LoginObservationRecorder observations;
    private final SecureRandom random = new SecureRandom();

    public AppleNativeLoginService(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthCryptoPort crypto, AppleLoginProviderPort provider, BooleanSupplier admission) {
        this(transactions, persistence, crypto, provider, admission, LoginObservationRecorder.NOOP);
    }

    public AppleNativeLoginService(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthCryptoPort crypto, AppleLoginProviderPort provider, BooleanSupplier admission, AuthObservationPort observations) {
        this.observations = new LoginObservationRecorder(observations);
        this.transactions = transactions; this.persistence = persistence; this.crypto = crypto;
        this.provider = provider; this.admission = admission; this.support = new LoginServiceSupport(crypto, persistence);
    }

    @Override public Started start(String target, String challenge) {
        return observed(Stage.ATTEMPT, () -> startAttempt(target, challenge));
    }

    private Started startAttempt(String target, String challenge) {
        requireAdmission();
        if (!("map".equals(target) || "archive".equals(target) || "me".equals(target))
                || !LoginProtocol.canonicalOpaque32(challenge)) throw failure(Code.AUTH_REQUEST_INVALID);
        String state = entropy(), nonce = entropy();
        return this.transactions.required(() -> {
            Instant now = this.persistence.databaseNow();
            var attempt = new NewLoginAttempt(UUID.randomUUID(), LoginProtocol.stateDigest(state), AuthChannel.NATIVE,
                    target, null, null, null, LoginProtocol.decodeOpaque32(challenge), PolicyDescriptor.absent(),
                    OAuthProvider.APPLE, LoginProtocol.verifierChallenge(nonce), "com.sm17.dotolink");
            if (this.persistence.reserveLoginAttempt(attempt, 10000, 10) != AttemptReservation.CREATED) {
                throw failure(Code.AUTH_RATE_LIMITED);
            }
            return new Started(state, nonce, now.plusSeconds(600));
        });
    }

    @Override public Completed complete(Complete command) {
        return observed(Stage.CALLBACK, () -> completeAttempt(command));
    }

    private Completed completeAttempt(Complete command) {
        requireAdmission();
        if (command == null || !LoginProtocol.canonicalOpaque32(command.state())) throw failure(Code.AUTH_LOGIN_STATE_INVALID);
        if (!LoginProtocol.canonicalOpaque32(command.verifier())) throw failure(Code.AUTH_LOGIN_BINDING_INVALID);
        if (command.authorizationCode() == null || !command.authorizationCode().matches("^[\\x21-\\x7e]{1,2048}$")
                || command.identityToken() == null || command.identityToken().length() > 16384
                || !command.identityToken().matches("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$")) {
            throw failure(Code.AUTH_REQUEST_INVALID);
        }
        byte[] digest = LoginProtocol.stateDigest(command.state());
        LoginAttempt attempt = this.transactions.required(() -> {
            var pending = this.persistence.findPendingLoginAttempt(digest)
                    .filter(value -> value.provider() == OAuthProvider.APPLE)
                    .orElseThrow(() -> failure(Code.AUTH_LOGIN_STATE_INVALID));
            byte[] challenge = LoginProtocol.verifierChallenge(command.verifier());
            if (!this.crypto.constantTimeEquals(pending.nativeTicketChallenge(), challenge)) throw failure(Code.AUTH_LOGIN_BINDING_INVALID);
            return this.persistence.claimAppleLoginAttempt(digest, challenge).orElseThrow(() -> failure(Code.AUTH_LOGIN_STATE_INVALID));
        });
        VerifiedLogin verified;
        try {
            verified = this.provider.verifyAndExchange(command.authorizationCode(), command.identityToken(),
                    attempt.appleNonceDigest(), this.persistence.databaseNow());
        } catch (AppleLoginProviderPort.ProviderFailure failure) {
            terminal(attempt);
            throw failure(failure.unavailable() ? Code.AUTH_PROVIDER_UNAVAILABLE : Code.AUTH_APPLE_CREDENTIAL_INVALID);
        } catch (RuntimeException failure) {
            terminal(attempt);
            throw failure(Code.AUTH_INTERNAL_RETRYABLE);
        }
        Decision decision;
        try { decision = this.transactions.required(() -> finalizeAttempt(attempt, verified)); }
        catch (RuntimeException failure) {
            terminal(attempt);
            throw failure(Code.AUTH_INTERNAL_RETRYABLE);
        }
        if (decision.code() != null) throw failure(decision.code());
        return decision.result();
    }

    private Decision finalizeAttempt(LoginAttempt original, VerifiedLogin verified) {
        var subject = new CanonicalAuthSubject(OAuthProvider.APPLE, verified.subject().value());
        var lookup = this.crypto.subjectLookup(subject);
        this.persistence.acquireSubjectLock(lookup);
        Instant now = this.persistence.databaseNow();
        var attempt = this.persistence.lockProcessingLoginAttempt(original.id()).orElse(null);
        Code rejected = null;
        if (attempt == null || attempt.provider() != OAuthProvider.APPLE || !attempt.expiresAt().isAfter(now)) rejected = Code.AUTH_LOGIN_STATE_INVALID;
        else if (this.persistence.hasActiveWithdrawal(lookup)) rejected = Code.AUTH_ACCOUNT_DELETION_PENDING;
        else if (attempt.securityOrder() <= this.persistence.maxActiveFenceOrder(lookup, now)) rejected = Code.AUTH_INTERNAL_RETRYABLE;
        var identity = rejected == null ? this.persistence.findIdentity(lookup, true) : IdentityLookup.missing();
        if (identity.state() == AuthIdentityState.SUSPENDED) rejected = Code.AUTH_ACCOUNT_DISABLED;
        if (rejected != null) {
            this.persistence.resolveLoginAttempt(original.id(), false, now);
            return new Decision(null, rejected);
        }
        boolean member = identity.state() != AuthIdentityState.MISSING;
        UUID holder = UUID.randomUUID();
        String table = member ? "auth_native_tickets" : "auth_signup_continuations";
        var sealed = this.support.sealHandoff(table, holder, subject, verified.email(), null);
        var ticket = this.crypto.issueCredential(member ? CredentialKind.NATIVE_TICKET : CredentialKind.SIGNUP_CONTINUATION);
        if (member) {
            this.support.refreshPersistedIdentity(identity, subject, verified.email(), null, now);
            this.persistence.replaceAppleIdentityToken(identity.identityId(),
                    this.support.sealAppleToken("auth_oauth_identities", identity.identityId(), verified.refreshToken()), UUID.randomUUID(), now);
            this.persistence.insertNativeTicket(new NewNativeTicket(holder, attempt.id(), ticket.digest(),
                    attempt.nativeTicketChallenge(), lookup, sealed.subject(), sealed.profile(), now));
        } else {
            this.persistence.insertSignupContinuation(new NewSignupContinuation(holder, attempt.id(), attempt.securityOrder(),
                    AuthChannel.NATIVE, attempt.returnTarget(), ticket.digest(), attempt.nativeTicketChallenge(), lookup,
                    sealed.subject(), sealed.profile(), now));
            this.persistence.storeAppleContinuationToken(holder, this.support.sealAppleToken(table, holder, verified.refreshToken()));
        }
        if (!this.persistence.resolveLoginAttempt(attempt.id(), true, now)) throw new IllegalStateException("Apple attempt consume lost");
        return new Decision(new Completed(member, ticket.wireValue(), now.plusSeconds(member ? 30 : 600), attempt.returnTarget()), null);
    }
    private <T> T observed(Stage stage, Supplier<T> action) {
        long started = this.observations.started();
        try {
            T result = action.get();
            observe(started, stage, Outcome.SUCCESS, Reason.NONE);
            return result;
        } catch (AuthSessionException failure) {
            switch (failure.code()) {
                case AUTH_DISABLED, AUTH_CHANNEL_DISABLED -> observe(started, stage, Outcome.DISABLED, Reason.DISABLED);
                case AUTH_REQUEST_INVALID -> observe(started, stage, Outcome.REJECTED, Reason.INVALID_REQUEST);
                case AUTH_LOGIN_STATE_INVALID -> observe(started, stage, Outcome.REJECTED, Reason.INVALID_STATE);
                case AUTH_LOGIN_BINDING_INVALID -> observe(started, stage, Outcome.REJECTED, Reason.INVALID_BINDING);
                case AUTH_APPLE_CREDENTIAL_INVALID -> observe(started, stage, Outcome.REJECTED, Reason.INVALID_CREDENTIAL);
                case AUTH_RATE_LIMITED -> observe(started, stage, Outcome.RETRYABLE_FAILURE, Reason.RATE_LIMITED);
                case AUTH_PROVIDER_UNAVAILABLE -> observe(started, stage, Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE);
                case AUTH_ACCOUNT_DISABLED -> observe(started, stage, Outcome.REJECTED, Reason.ACCOUNT_UNAVAILABLE);
                case AUTH_ACCOUNT_DELETION_PENDING -> observe(started, stage, Outcome.RETRYABLE_FAILURE, Reason.ACCOUNT_UNAVAILABLE);
                default -> observe(started, stage, Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE);
            }
            throw failure;
        } catch (RuntimeException failure) {
            observe(started, stage, Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE);
            throw failure;
        }
    }

    private void observe(long started, Stage stage, Outcome outcome, Reason reason) {
        this.observations.record(started,
                latency -> new AuthObservation(Channel.NATIVE, stage, outcome, reason, "apple", latency));
    }

    private void terminal(LoginAttempt attempt) {
        this.transactions.required(() -> { this.persistence.resolveLoginAttempt(attempt.id(), false, this.persistence.databaseNow()); return null; });
    }
    private void requireAdmission() { if (!this.admission.getAsBoolean()) throw failure(Code.AUTH_DISABLED); }
    private String entropy() { byte[] bytes = new byte[32]; this.random.nextBytes(bytes); return LoginProtocol.opaque32(bytes); }
    private static AuthSessionException failure(Code code) { return new AuthSessionException(code); }
    private record Decision(Completed result, Code code) { }
}
