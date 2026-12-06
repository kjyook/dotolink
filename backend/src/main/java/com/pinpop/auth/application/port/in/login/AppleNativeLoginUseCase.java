package com.pinpop.auth.application.port.in.login;

import java.time.Instant;

public interface AppleNativeLoginUseCase {
    Started start(String returnTarget, String nativeTicketChallenge);
    Completed complete(Complete command);
    record Complete(String state, String verifier, String authorizationCode, String identityToken) {
        @Override public String toString() { return "AppleLoginComplete[redacted]"; }
    }
    record Started(String state, String nonce, Instant expiresAt) {
        @Override public String toString() { return "AppleLoginStarted[redacted]"; }
    }
    record Completed(boolean membership, String ticket, Instant expiresAt, String returnTarget) {
        @Override public String toString() { return "AppleLoginCompleted[redacted]"; }
    }
}
