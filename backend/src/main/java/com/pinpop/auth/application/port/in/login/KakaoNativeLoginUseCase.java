package com.pinpop.auth.application.port.in.login;

import java.time.Instant;

public interface KakaoNativeLoginUseCase {
    Started start(String returnTarget, String nativeTicketChallenge);
    Completed complete(Complete command);
    record Complete(String state, String verifier, String accessToken) {
        @Override public String toString() { return "KakaoNativeComplete[redacted]"; }
    }
    record Started(String state, String authorizationUrl, Instant expiresAt) {
        @Override public String toString() { return "KakaoNativeStarted[redacted]"; }
    }
    record Completed(boolean membership, String ticket, Instant expiresAt, String returnTarget) {
        @Override public String toString() { return "KakaoNativeCompleted[redacted]"; }
    }
}
