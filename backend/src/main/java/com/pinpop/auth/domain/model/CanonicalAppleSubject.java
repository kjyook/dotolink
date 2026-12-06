package com.pinpop.auth.domain.model;

/** Apple subjects are case-sensitive opaque ASCII, never email or a numeric Kakao ID. */
public record CanonicalAppleSubject(String value) {
    public CanonicalAppleSubject {
        if (value == null || !value.matches("^[\\x21-\\x7e]{1,255}$")) {
            throw new IllegalArgumentException("invalid Apple subject");
        }
    }

    @Override
    public String toString() { return "CanonicalAppleSubject[redacted]"; }
}
