package com.pinpop.extractionjob.infrastructure.crypto;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class KeyringValidation {

	private KeyringValidation() {
	}

	static Map<String, byte[]> copy(Map<String, byte[]> source) {
		Objects.requireNonNull(source, "keys");
		Map<String, byte[]> result = new LinkedHashMap<>();
		for (Map.Entry<String, byte[]> entry : source.entrySet()) {
			String keyId = entry.getKey();
			byte[] key = entry.getValue();
			if (keyId == null || !keyId.matches("[a-z0-9][a-z0-9_-]{0,31}")
					|| key == null || key.length != 32 || result.put(keyId, key.clone()) != null) {
				throw new IllegalArgumentException("invalid extraction keyring");
			}
		}
		if (result.isEmpty()) {
			throw new IllegalArgumentException("extraction keyring must not be empty");
		}
		return Map.copyOf(result);
	}

	static String active(Map<String, byte[]> keys, String activeKeyId) {
		if (activeKeyId == null || !keys.containsKey(activeKeyId)) {
			throw new IllegalArgumentException("active extraction key is unavailable");
		}
		return activeKeyId;
	}
}
