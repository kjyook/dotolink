package com.pinpop.modelinference.application.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Observation hashes over the exact UTF-8 bytes of the supplied value, so consumers keeping
 * their historical byte-level canonicalization keep their historical hash values.
 */
final class PromptDigests {

	private PromptDigests() {
	}

	static String sha256OfUtf8(String value) {
		Objects.requireNonNull(value, "value");
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return "sha256:" + HexFormat.of()
				.formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 must be available", exception);
		}
	}
}
