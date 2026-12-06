package com.pinpop.extractionjob.infrastructure.crypto;

import java.util.Map;

import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;

public final class InMemoryExtractionDigestKeys implements ExtractionDigestKeys {

	private final Map<String, byte[]> keys;
	private final String activeKeyId;

	public InMemoryExtractionDigestKeys(Map<String, byte[]> keys, String activeKeyId) {
		this.keys = KeyringValidation.copy(keys);
		this.activeKeyId = KeyringValidation.active(this.keys, activeKeyId);
	}

	@Override
	public String activeKeyId() {
		return this.activeKeyId;
	}

	@Override
	public byte[] key(String keyId) {
		byte[] value = this.keys.get(keyId);
		if (value == null) {
			throw new IllegalStateException("referenced extraction digest key is unavailable");
		}
		return value.clone();
	}

	@Override
	public java.util.Set<String> keyIds() {
		return java.util.Set.copyOf(this.keys.keySet());
	}
}
