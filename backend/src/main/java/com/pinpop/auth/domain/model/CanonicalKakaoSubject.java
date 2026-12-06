package com.pinpop.auth.domain.model;

/** Canonical positive signed-64-bit decimal Kakao service-user identifier. */
public record CanonicalKakaoSubject(String value) {

	public CanonicalKakaoSubject {
		if (value == null || value.isEmpty()) {
			throw new IllegalArgumentException("Kakao subject must be a canonical positive decimal");
		}
		long parsed;
		try {
			parsed = Long.parseLong(value);
		}
		catch (NumberFormatException failure) {
			throw new IllegalArgumentException("Kakao subject must be a canonical positive decimal", failure);
		}
		if (parsed <= 0 || !Long.toString(parsed).equals(value)) {
			throw new IllegalArgumentException("Kakao subject must be a canonical positive decimal");
		}
	}

}
