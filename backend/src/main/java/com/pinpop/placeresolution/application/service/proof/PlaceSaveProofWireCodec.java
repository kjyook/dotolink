package com.pinpop.placeresolution.application.service.proof;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Exact four-segment AES-256-GCM wire envelope. */
final class PlaceSaveProofWireCodec {

	private static final Pattern KID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

	private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");

	private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

	private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

	private static final int NONCE_BYTES = 12;

	private static final int GCM_TAG_BITS = 128;

	private final SecureRandom secureRandom;

	PlaceSaveProofWireCodec(SecureRandom secureRandom) {
		this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom");
	}

	String encrypt(String kid, SecretKey key, byte[] plaintext) throws GeneralSecurityException {
		byte[] nonce = new byte[NONCE_BYTES];
		this.secureRandom.nextBytes(nonce);
		return encrypt(kid, key, plaintext, nonce);
	}

	String encrypt(String kid, SecretKey key, byte[] plaintext, byte[] nonce)
			throws GeneralSecurityException {
		return encrypt(kid, key, plaintext, nonce, null);
	}

	String encryptForPurpose(String kid, SecretKey key, byte[] plaintext, String purpose)
			throws GeneralSecurityException {
		byte[] nonce = new byte[NONCE_BYTES];
		this.secureRandom.nextBytes(nonce);
		return encrypt(kid, key, plaintext, nonce, purpose);
	}

	private String encrypt(String kid, SecretKey key, byte[] plaintext, byte[] nonce, String purpose)
			throws GeneralSecurityException {
		Objects.requireNonNull(key, "key");
		Objects.requireNonNull(plaintext, "plaintext");
		if (!KID.matcher(kid).matches() || nonce.length != NONCE_BYTES
				|| plaintext.length < 1
				|| plaintext.length > PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) {
			throw new IllegalArgumentException("place save proof encryption input is invalid");
		}
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, nonce));
		cipher.updateAAD(aad(kid, purpose));
		byte[] ciphertextAndTag = cipher.doFinal(plaintext);
		String token = PlaceSaveProofContract.WIRE_PREFIX + "." + kid + "."
				+ ENCODER.encodeToString(nonce) + "."
				+ ENCODER.encodeToString(ciphertextAndTag);
		if (asciiLength(token) > PlaceSaveProofContract.MAX_TOKEN_BYTES) {
			throw new TokenTooLargeException();
		}
		return token;
	}

	static ParsedWire parse(String token) throws TokenTooLargeException, InvalidWireException {
		if (utf8LengthOverBound(token, PlaceSaveProofContract.MAX_TOKEN_BYTES)) {
			throw new TokenTooLargeException();
		}
		if (token == null || token.isEmpty() || !token.chars().allMatch(character -> character < 128)) {
			throw new InvalidWireException();
		}
		int first = token.indexOf('.');
		int second = first < 0 ? -1 : token.indexOf('.', first + 1);
		int third = second < 0 ? -1 : token.indexOf('.', second + 1);
		if (first < 0 || second < 0 || third < 0 || token.indexOf('.', third + 1) >= 0
				|| !PlaceSaveProofContract.WIRE_PREFIX.equals(token.substring(0, first))) {
			throw new InvalidWireException();
		}
		String kid = token.substring(first + 1, second);
		String nonceSegment = token.substring(second + 1, third);
		String ciphertextSegment = token.substring(third + 1);
		if (!KID.matcher(kid).matches() || nonceSegment.length() != 16
				|| !BASE64URL.matcher(nonceSegment).matches()
				|| !BASE64URL.matcher(ciphertextSegment).matches()) {
			throw new InvalidWireException();
		}
		byte[] nonce = decodeCanonical(nonceSegment);
		byte[] ciphertextAndTag = decodeCanonical(ciphertextSegment);
		if (nonce.length != NONCE_BYTES || ciphertextAndTag.length < 17
				|| ciphertextAndTag.length
						> PlaceSaveProofContract.MAX_CIPHERTEXT_AND_TAG_BYTES) {
			throw new InvalidWireException();
		}
		return new ParsedWire(kid, nonce, ciphertextAndTag);
	}

	static byte[] decrypt(ParsedWire wire, SecretKey key) throws GeneralSecurityException {
		return decryptForPurpose(wire, key, null);
	}

	static byte[] decryptForPurpose(ParsedWire wire, SecretKey key, String purpose) throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, wire.nonce()));
		cipher.updateAAD(aad(wire.kid(), purpose));
		return cipher.doFinal(wire.ciphertextAndTag());
	}

	private static byte[] decodeCanonical(String segment) throws InvalidWireException {
		try {
			byte[] decoded = DECODER.decode(segment);
			if (!ENCODER.encodeToString(decoded).equals(segment)) {
				throw new InvalidWireException();
			}
			return decoded;
		}
		catch (IllegalArgumentException exception) {
			throw new InvalidWireException();
		}
	}

	private static byte[] aad(String kid, String purpose) {
		byte[] context = PlaceSaveProofContract.AAD_CONTEXT.getBytes(StandardCharsets.UTF_8);
		byte[] keyId = kid.getBytes(StandardCharsets.US_ASCII);
		byte[] aad = Arrays.copyOf(context, context.length + 1 + keyId.length);
		System.arraycopy(keyId, 0, aad, context.length + 1, keyId.length);
		if (purpose == null) return aad;
		byte[] suffix = purpose.getBytes(StandardCharsets.UTF_8);
		byte[] separated = Arrays.copyOf(aad, aad.length + 1 + suffix.length);
		System.arraycopy(suffix, 0, separated, aad.length + 1, suffix.length);
		return separated;
	}

	private static int asciiLength(String value) {
		return value.getBytes(StandardCharsets.US_ASCII).length;
	}

	private static boolean utf8LengthOverBound(String value, int bound) {
		if (value == null) {
			return false;
		}
		long length = 0;
		for (int index = 0; index < value.length(); ) {
			int codePoint = value.codePointAt(index);
			index += Character.charCount(codePoint);
			length += codePoint <= 0x7f ? 1 : codePoint <= 0x7ff ? 2
					: codePoint <= 0xffff ? 3 : 4;
			if (length > bound) {
				return true;
			}
		}
		return false;
	}

	record ParsedWire(String kid, byte[] nonce, byte[] ciphertextAndTag) {

		ParsedWire {
			nonce = nonce.clone();
			ciphertextAndTag = ciphertextAndTag.clone();
		}

		@Override
		public byte[] nonce() {
			return this.nonce.clone();
		}

		@Override
		public byte[] ciphertextAndTag() {
			return this.ciphertextAndTag.clone();
		}

		@Override
		public String toString() {
			return "ParsedWire[fields=<redacted>]";
		}
	}

	static final class TokenTooLargeException extends RuntimeException {

		private static final long serialVersionUID = 1L;
	}

	static final class InvalidWireException extends Exception {

		private static final long serialVersionUID = 1L;
	}
}
