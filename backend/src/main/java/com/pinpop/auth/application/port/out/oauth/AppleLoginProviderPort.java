package com.pinpop.auth.application.port.out.oauth;

import java.time.Instant;
import com.pinpop.auth.domain.model.CanonicalAppleSubject;

/** A one-shot Native code exchange. Returned secrets never leave the server custody boundary. */
public interface AppleLoginProviderPort {
    VerifiedLogin verifyAndExchange(String code, String identityToken, byte[] nonceDigest, Instant databaseNow);

    record VerifiedLogin(CanonicalAppleSubject subject, String email, String refreshToken) {
        public VerifiedLogin {
            if (subject == null || refreshToken == null || !refreshToken.matches("^[\\x21-\\x7e]{1,8192}$")) {
                throw new IllegalArgumentException("invalid verified Apple login");
            }
        }
        @Override public String toString() { return "VerifiedAppleLogin[redacted]"; }
    }

    final class ProviderFailure extends RuntimeException {
        private final boolean unavailable;
        public ProviderFailure(boolean unavailable) {
            super("Apple authentication failed");
            this.unavailable = unavailable;
        }
        public boolean unavailable() { return this.unavailable; }
    }
}
