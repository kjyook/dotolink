package com.pinpop.auth.domain.login;

/** Closed v1 provider wire identifier. */
public enum OAuthProvider {
	KAKAO("kakao"),
    APPLE("apple");

	private final String wireValue;

	OAuthProvider(String wireValue) {
		this.wireValue = wireValue;
	}

    public static OAuthProvider fromWire(String value) {
        return switch (value) {
            case "kakao" -> KAKAO;
            case "apple" -> APPLE;
            default -> throw new IllegalArgumentException("invalid auth provider");
        };
    }

	public String wireValue() {
		return this.wireValue;
	}
}
