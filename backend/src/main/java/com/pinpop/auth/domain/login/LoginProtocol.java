package com.pinpop.auth.domain.login;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;

/** Canonical state, verifier, challenge and URI-component grammar. */
public final class LoginProtocol {

	private static final byte[] STATE_DOMAIN =
			"pinpop-oauth-state-v1\0".getBytes(StandardCharsets.UTF_8);

	private LoginProtocol() {
	}

	public static String opaque32(byte[] entropy) {
		if (entropy == null || entropy.length != 32) {
			throw new IllegalArgumentException("login entropy must be exactly 32 bytes");
		}
		return Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
	}

	public static boolean canonicalOpaque32(String value) {
		if (value == null || value.length() != 43
				|| !value.matches("^[A-Za-z0-9_-]{43}$")) {
			return false;
		}
		try {
			byte[] decoded = Base64.getUrlDecoder().decode(value);
			return decoded.length == 32 && value.equals(opaque32(decoded));
		}
		catch (IllegalArgumentException failure) {
			return false;
		}
	}

	public static byte[] decodeOpaque32(String value) {
		if (!canonicalOpaque32(value)) {
			throw new IllegalArgumentException("invalid opaque 256-bit value");
		}
		return Base64.getUrlDecoder().decode(value);
	}

	public static byte[] stateDigest(String state) {
		if (!canonicalOpaque32(state)) {
			throw new IllegalArgumentException("invalid OAuth state");
		}
		MessageDigest digest = sha256();
		digest.update(STATE_DOMAIN);
		return digest.digest(state.getBytes(StandardCharsets.US_ASCII));
	}

	public static byte[] verifierChallenge(String verifier) {
		if (!canonicalOpaque32(verifier)) {
			throw new IllegalArgumentException("invalid handoff verifier");
		}
		return sha256().digest(verifier.getBytes(StandardCharsets.US_ASCII));
	}

	public static String pkceChallenge(String verifier) {
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString(verifierChallenge(verifier));
	}

	public static String rfc3986(String value) {
		if (value == null) {
			throw new IllegalArgumentException("URI component is required");
		}
		StringBuilder encoded = new StringBuilder();
		for (byte item : value.getBytes(StandardCharsets.UTF_8)) {
			int unsigned = item & 0xff;
			if (unsigned >= 'A' && unsigned <= 'Z' || unsigned >= 'a' && unsigned <= 'z'
					|| unsigned >= '0' && unsigned <= '9' || unsigned == '-'
					|| unsigned == '.' || unsigned == '_' || unsigned == '~') {
				encoded.append((char) unsigned);
			}
			else {
				encoded.append('%');
				encoded.append(Character.toUpperCase(Character.forDigit(unsigned >>> 4, 16)));
				encoded.append(Character.toUpperCase(Character.forDigit(unsigned & 0x0f, 16)));
			}
		}
		return encoded.toString();
	}

	public static String canonicalInstant(Instant instant) {
		String value = instant.toString();
		if (!Instant.parse(value).equals(instant) || !value.endsWith("Z")) {
			throw new IllegalArgumentException("timestamp is not canonical UTC");
		}
		return value;
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 is unavailable", impossible);
		}
	}
}
