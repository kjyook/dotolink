package com.pinpop.placeresolution.application.service.proof;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Strict, redacted AES-256 keyring parsed once during API composition. */
public final class PlaceSaveProofKeyring {

	private static final Pattern KID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

	private static final Pattern ENCODED_KEY = Pattern.compile("[A-Za-z0-9_-]{43}");

	private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

	private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

	private final String activeKid;

	private final Map<String, SecretKey> keys;

	private PlaceSaveProofKeyring(String activeKid, Map<String, SecretKey> keys) {
		this.activeKid = activeKid;
		this.keys = Map.copyOf(keys);
	}

	public static PlaceSaveProofKeyring parse(String encodedKeys, String activeKid) {
		String keysValue = encodedKeys == null ? "" : encodedKeys;
		String activeValue = activeKid == null ? "" : activeKid;
		if (keysValue.isEmpty() && activeValue.isEmpty()) {
			return new PlaceSaveProofKeyring(null, Map.of());
		}
		try {
			return parseEnabled(keysValue, activeValue);
		}
		catch (RuntimeException exception) {
			throw new IllegalArgumentException("place save proof keyring configuration is invalid");
		}
	}

	private static PlaceSaveProofKeyring parseEnabled(String encodedKeys, String activeKid) {
		if (encodedKeys.isEmpty() || activeKid.isEmpty()
				|| utf8LengthOverBound(encodedKeys, 512) || activeKid.length() > 32
				|| containsWhitespace(encodedKeys) || containsWhitespace(activeKid)
				|| !KID.matcher(activeKid).matches()) {
			throw new IllegalArgumentException();
		}
		String[] entries = encodedKeys.split(",", -1);
		if (entries.length < 1 || entries.length > 4) {
			throw new IllegalArgumentException();
		}
		Map<String, SecretKey> parsed = new LinkedHashMap<>();
		List<byte[]> decodedKeys = new ArrayList<>();
		try {
			for (String entry : entries) {
				int separator = entry.indexOf('=');
				if (separator < 1 || separator != entry.lastIndexOf('=')) {
					throw new IllegalArgumentException();
				}
				String kid = entry.substring(0, separator);
				String encodedKey = entry.substring(separator + 1);
				if (!KID.matcher(kid).matches() || !ENCODED_KEY.matcher(encodedKey).matches()
						|| parsed.containsKey(kid)) {
					throw new IllegalArgumentException();
				}
				byte[] decoded = DECODER.decode(encodedKey);
				try {
					if (decoded.length != 32 || !ENCODER.encodeToString(decoded).equals(encodedKey)
							|| decodedKeys.stream()
									.anyMatch(existing -> Arrays.equals(existing, decoded))) {
						throw new IllegalArgumentException();
					}
					decodedKeys.add(decoded.clone());
					parsed.put(kid, new SecretKeySpec(decoded, "AES"));
				}
				finally {
					Arrays.fill(decoded, (byte) 0);
				}
			}
			if (!parsed.containsKey(activeKid)) {
				throw new IllegalArgumentException();
			}
			return new PlaceSaveProofKeyring(activeKid, parsed);
		}
		finally {
			decodedKeys.forEach(bytes -> Arrays.fill(bytes, (byte) 0));
		}
	}

	private static boolean containsWhitespace(String value) {
		return value.codePoints().anyMatch(Character::isWhitespace);
	}

	private static boolean utf8LengthOverBound(String value, int bound) {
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

	public Capability capability() {
		return this.keys.isEmpty() ? Capability.DISABLED : Capability.READY;
	}

	boolean enabled() {
		return !this.keys.isEmpty();
	}

	String activeKid() {
		return this.activeKid;
	}

	SecretKey activeKey() {
		return this.keys.get(this.activeKid);
	}

	SecretKey key(String kid) {
		return this.keys.get(kid);
	}

	int size() {
		return this.keys.size();
	}

	@Override
	public String toString() {
		return "PlaceSaveProofKeyring[capability=" + capability()
				+ ", keyCount=" + this.keys.size() + ", keys=<redacted>]";
	}

	public enum Capability {
		DISABLED,
		READY
	}
}
