package com.pinpop.auth.domain.model;

import com.pinpop.auth.domain.login.OAuthProvider;

/** The two supported providers retain their own subject grammar. */
public record CanonicalAuthSubject(OAuthProvider provider, String value) {
    public CanonicalAuthSubject {
        if (provider == null) throw new IllegalArgumentException("provider is required");
        if (provider == OAuthProvider.KAKAO) new CanonicalKakaoSubject(value);
        else new CanonicalAppleSubject(value);
    }
    @Override public String toString() { return "CanonicalAuthSubject[redacted]"; }
}
