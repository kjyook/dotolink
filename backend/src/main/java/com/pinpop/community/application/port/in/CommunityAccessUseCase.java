package com.pinpop.community.application.port.in;

import java.util.UUID;

/** Native Bearer access for community routes; the codes mirror the existing auth problem vocabulary. */
public interface CommunityAccessUseCase {
    UUID resolve(String bearer);

    enum Code {
        AUTH_DISABLED, AUTH_CHANNEL_DISABLED, AUTH_ACCESS_MISSING, AUTH_ACCESS_INVALID, AUTH_ACCESS_EXPIRED, AUTH_CREDENTIAL_MALFORMED,
        AUTH_CREDENTIAL_CONFLICT, AUTH_SESSION_CONFIRMATION_REQUIRED, AUTH_POLICY_ACCEPTANCE_REQUIRED, AUTH_ACCOUNT_DISABLED,
        AUTH_ACCOUNT_DELETION_PENDING, AUTH_FORBIDDEN, AUTH_INTERNAL_RETRYABLE
    }

    final class Denied extends RuntimeException {
        private final Code code;
        public Denied(Code code) { super(code.name(), null, false, false); this.code = code; }
        public Code code() { return code; }
    }
}
