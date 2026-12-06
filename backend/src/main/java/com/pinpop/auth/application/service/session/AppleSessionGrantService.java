package com.pinpop.auth.application.service.session;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.*;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort;
import com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.*;
import com.pinpop.auth.application.port.out.persistence.*;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.AppleIdentity;
import com.pinpop.auth.domain.model.*;

/** Claims at most one grant check per 24 hours, never holding DB locks across HTTP. */
public final class AppleSessionGrantService {
    private final AuthTransactionPort transactions;
    private final AuthPersistencePort persistence;
    private final AuthSessionPersistencePort sessions;
    private final AuthUnlinkPersistencePort unlink;
    private final AuthCryptoPort crypto;
    private final AppleAccountProviderPort provider;
    private final AuthObservationPort observations;

    public AppleSessionGrantService(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthSessionPersistencePort sessions, AuthUnlinkPersistencePort unlink, AuthCryptoPort crypto,
            AppleAccountProviderPort provider, AuthObservationPort observations) {
        this.transactions=transactions; this.persistence=persistence; this.sessions=sessions;
        this.unlink=unlink; this.crypto=crypto; this.provider=provider; this.observations=observations;
    }

    /** The callback validates the local credential while holding locks in subject-first order. */
    public SubjectLookup check(UUID userId, BooleanSupplier validRefresh) {
        AppleIdentity discovered = this.persistence.findAppleIdentity(userId, false).orElse(null);
        if (discovered == null) return null;
        Claim claim = this.transactions.required(() -> {
            this.persistence.acquireSubjectLock(discovered.lookup());
            AppleIdentity current = this.persistence.findAppleIdentity(userId, true).orElse(null);
            if (!validRefresh.getAsBoolean() || current == null) return new Claim(null, null, false);
            if (!current.lookup().equals(discovered.lookup())) throw new IllegalStateException("Apple identity changed");
            // The null token case precedes any last-check arithmetic.
            if (current.token() == null) return new Claim(null, null, true);
            Instant now = this.persistence.databaseNow();
            return this.persistence.claimAppleGrantCheck(current.id(), current.generation(), now)
                    ? new Claim(current, now, false) : new Claim(null, null, false);
        });
        if (claim.missing()) throw new AuthSessionException(AuthSessionException.Code.AUTH_SESSION_REVOKED);
        if (claim.identity() != null) perform(claim);
        return discovered.lookup();
    }

    private void perform(Claim claim) {
        long started = System.nanoTime();
        AppleIdentity identity = claim.identity();
        byte[] token = null; byte[] subject = null;
        GrantResult result;
        try {
            token = this.crypto.decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, tokenOwner(identity.id()), identity.token());
            subject = this.crypto.decrypt(EncryptionPurpose.PII,
                    new AeadContext("provider-subject", "apple", "auth_oauth_identities", identity.id()), identity.subject());
            result = this.provider.checkGrant(new String(token, StandardCharsets.US_ASCII),
                    new CanonicalAppleSubject(new String(subject, StandardCharsets.US_ASCII)), claim.at());
            if (result == null) result = new GrantResult(GrantStatus.UNAVAILABLE, null);
        } catch (RuntimeException failure) { result = new GrantResult(GrantStatus.UNAVAILABLE, null); }
        finally { if (subject != null) Arrays.fill(subject, (byte) 0); }
        try {
            observe(result.status(), started);
            if (result.status() == GrantStatus.UNAVAILABLE) return;
            GrantResult completed = result;
            byte[] originalToken = token;
            this.transactions.required(() -> {
                this.persistence.acquireSubjectLock(identity.lookup());
                AppleIdentity current = this.persistence.findAppleIdentity(identity.userId(), true).orElse(null);
                if (current == null || !identity.id().equals(current.id())
                        || !identity.generation().equals(current.generation())) return;
                if (completed.status() == GrantStatus.INVALID_GRANT) {
                    if (this.persistence.completeAppleGrantCheck(identity.id(), identity.generation(), null, null, true)) {
                        Instant now = this.persistence.databaseNow();
                        this.persistence.terminalizeTemporaryState(identity.lookup(), this.unlink.nextSecurityOrder(), now);
                        this.sessions.revokeUserSessions(identity.userId(), AuthSessionClosedReason.APPLE_GRANT_INVALID, now);
                    }
                } else if (completed.refreshToken() != null) {
                    byte[] replacement = completed.refreshToken().getBytes(StandardCharsets.US_ASCII);
                    try {
                        if (!Arrays.equals(originalToken, replacement)) {
                            EncryptedValue encrypted = this.crypto.encrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,
                                    tokenOwner(identity.id()), replacement);
                            this.persistence.completeAppleGrantCheck(identity.id(), identity.generation(), encrypted, UUID.randomUUID(), false);
                        }
                    } finally { Arrays.fill(replacement, (byte) 0); }
                }
            });
        } finally { if (token != null) Arrays.fill(token, (byte) 0); }
    }

    private void observe(GrantStatus status, long started) {
        try {
            this.observations.record(new AuthObservation(Channel.NATIVE, Stage.PROVIDER_TOKEN,
                    status == GrantStatus.VALID ? Outcome.SUCCESS : status == GrantStatus.INVALID_GRANT
                            ? Outcome.REJECTED : Outcome.RETRYABLE_FAILURE,
                    status == GrantStatus.VALID ? Reason.NONE : status == GrantStatus.INVALID_GRANT
                            ? Reason.INVALID_CREDENTIAL : Reason.PROVIDER_UNAVAILABLE,
                    "apple", Duration.ofNanos(Math.max(0, System.nanoTime()-started))));
        } catch (RuntimeException ignored) { }
    }
    private static AeadContext tokenOwner(UUID id) {
        return new AeadContext("apple-refresh-token-v1", "apple", "auth_oauth_identities", id);
    }
    private record Claim(AppleIdentity identity, Instant at, boolean missing) { }
}
