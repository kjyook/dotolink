package com.pinpop.extractionjob.infrastructure.crypto;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** Strict keyId=canonical-base64url32 list; first entry is the active writer key. */
public final class ExtractionKeyringParser {

	private ExtractionKeyringParser() {}

	public static Parsed parse(String encoded) {
		if (encoded == null || encoded.isEmpty() || encoded.chars().anyMatch(Character::isWhitespace)) {
			throw new IllegalArgumentException("extraction keyring is missing or malformed");
		}
		String[] entries = encoded.split(",", -1);
		if (entries.length < 1 || entries.length > 3) throw new IllegalArgumentException("extraction keyring must retain one to three keys");
		Map<String, byte[]> keys = new LinkedHashMap<>();
		String active = null;
		for (String entry : entries) {
			int separator = entry.indexOf('=');
			if (separator < 1 || separator != entry.lastIndexOf('=')) throw new IllegalArgumentException("malformed extraction key entry");
			String keyId = entry.substring(0, separator);
			String text = entry.substring(separator + 1);
			if (!keyId.matches("[a-z0-9][a-z0-9_-]{0,31}") || !text.matches("[A-Za-z0-9_-]{43}")) throw new IllegalArgumentException("malformed extraction key entry");
			byte[] key;
			try { key = Base64.getUrlDecoder().decode(text); }
			catch (IllegalArgumentException exception) { throw new IllegalArgumentException("malformed extraction key", exception); }
			if (key.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(key).equals(text)
					|| keys.put(keyId, key) != null) throw new IllegalArgumentException("non-canonical or duplicate extraction key");
			if (active == null) active = keyId;
		}
		return new Parsed(keys, active);
	}

	public record Parsed(Map<String, byte[]> keys, String activeKeyId) {
		public Parsed {
			keys = Map.copyOf(keys);
		}
	}
}
