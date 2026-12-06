package com.pinpop.auth.infrastructure.crypto;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Strict one-writer, at-most-two-retained-read keyring parser. */
final class SecretKeyring {

	private static final Pattern KEY_ID = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,31}$");

	private static final Pattern BASE64URL_32 = Pattern.compile("^[A-Za-z0-9_-]{43}$");

	private final LinkedHashMap<String, byte[]> keys;

	private final String activeKeyId;

	private SecretKeyring(LinkedHashMap<String, byte[]> keys, String activeKeyId) {
		this.keys = keys;
		this.activeKeyId = activeKeyId;
	}

	static SecretKeyring parse(String encoded, String activeKeyId) {
		if (encoded == null || encoded.isEmpty() || encoded.indexOf(' ') >= 0
				|| encoded.indexOf('\t') >= 0 || encoded.indexOf('\n') >= 0
				|| activeKeyId == null || !KEY_ID.matcher(activeKeyId).matches()) {
			throw new IllegalArgumentException("invalid auth keyring");
		}
		String[] entries = encoded.split(",", -1);
		if (entries.length < 1 || entries.length > 3) {
			throw new IllegalArgumentException("auth keyring must contain one to three entries");
		}
		LinkedHashMap<String, byte[]> parsed = new LinkedHashMap<>();
		List<String> encodedKeys = new ArrayList<>();
		for (String entry : entries) {
			int separator = entry.indexOf('=');
			if (separator <= 0 || separator != entry.lastIndexOf('=')) {
				throw new IllegalArgumentException("invalid auth keyring entry");
			}
			String keyId = entry.substring(0, separator);
			String keyText = entry.substring(separator + 1);
			if (!KEY_ID.matcher(keyId).matches() || !BASE64URL_32.matcher(keyText).matches()
					|| parsed.containsKey(keyId) || encodedKeys.contains(keyText)) {
				throw new IllegalArgumentException("invalid or duplicate auth keyring entry");
			}
			byte[] key;
			try {
				key = Base64.getUrlDecoder().decode(keyText);
			}
			catch (IllegalArgumentException failure) {
				throw new IllegalArgumentException("invalid auth keyring key", failure);
			}
			if (key.length != 32
					|| !Base64.getUrlEncoder().withoutPadding().encodeToString(key).equals(keyText)) {
				throw new IllegalArgumentException("auth key must canonically decode to 32 bytes");
			}
			parsed.put(keyId, key);
			encodedKeys.add(keyText);
		}
		if (!parsed.containsKey(activeKeyId)) {
			throw new IllegalArgumentException("active key id is absent from auth keyring");
		}
		return new SecretKeyring(parsed, activeKeyId);
	}

	String activeKeyId() {
		return this.activeKeyId;
	}

	byte[] activeKey() {
		return this.keys.get(this.activeKeyId).clone();
	}

	byte[] require(String keyId) {
		byte[] key = this.keys.get(keyId);
		if (key == null) {
			throw new IllegalStateException("required retained auth key is unavailable");
		}
		return key.clone();
	}

	List<Map.Entry<String, byte[]>> entries() {
		return this.keys.entrySet().stream()
				.map(entry -> Map.entry(entry.getKey(), entry.getValue().clone()))
				.toList();
	}

	List<String> canonicalKeys() {
		return this.keys.values().stream()
				.map(value -> Base64.getUrlEncoder().withoutPadding().encodeToString(value))
				.toList();
	}
}
