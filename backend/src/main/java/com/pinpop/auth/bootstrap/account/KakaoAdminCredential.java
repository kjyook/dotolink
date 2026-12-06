package com.pinpop.auth.bootstrap.account;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Non-printing configured Kakao Admin-key bytes. */
public final class KakaoAdminCredential {

	private final byte[] value;

	public KakaoAdminCredential(String value) {
		if (value == null || value.isEmpty() || value.length() > 256
				|| !value.chars().allMatch(character -> character >= 0x21 && character <= 0x7e)) {
			throw new IllegalArgumentException("invalid Kakao Admin key");
		}
		this.value = value.getBytes(StandardCharsets.US_ASCII);
	}

	public byte[] bytes() {
		return Arrays.copyOf(this.value, this.value.length);
	}

	public String headerValue() {
		return new String(this.value, StandardCharsets.US_ASCII);
	}

	@Override
	public String toString() {
		return "KakaoAdminCredential[redacted]";
	}
}
