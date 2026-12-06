package com.pinpop.auth.application.port.out.oauth;

import java.time.Duration;
import java.time.Instant;
import com.pinpop.auth.domain.model.CanonicalAppleSubject;

/** One-shot provider operations; failures never carry provider text or credentials. */
public interface AppleAccountProviderPort {
    GrantResult checkGrant(String refreshToken, CanonicalAppleSubject subject, Instant databaseNow);
    Revocation revoke(String refreshToken, Instant databaseNow, Duration timeout);

    enum Revocation { COMPLETED, UNAVAILABLE, UNEXPECTED }
    enum GrantStatus { VALID, INVALID_GRANT, UNAVAILABLE }
    record GrantResult(GrantStatus status, String refreshToken) {
        public GrantResult {
            if (status == null || refreshToken != null && (status != GrantStatus.VALID
                    || !refreshToken.matches("^[\\x21-\\x7e]{1,8192}$"))) {
                throw new IllegalArgumentException("invalid Apple grant result");
            }
        }
        @Override public String toString() { return "AppleGrantResult[" + status + ",redacted]"; }
    }
    static AppleAccountProviderPort unavailable() {
        return new AppleAccountProviderPort() {
            public GrantResult checkGrant(String token, CanonicalAppleSubject subject, Instant now) {
                return new GrantResult(GrantStatus.UNAVAILABLE, null);
            }
            public Revocation revoke(String token, Instant now, Duration timeout) { return Revocation.UNAVAILABLE; }
        };
    }
}
