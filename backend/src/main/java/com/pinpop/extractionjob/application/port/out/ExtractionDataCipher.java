package com.pinpop.extractionjob.application.port.out;

import java.util.Set;

public interface ExtractionDataCipher {

	default String activeKeyId() { return null; }

	default Set<String> keyIds() { return Set.of(); }

	Envelope encrypt(byte[] plaintext, byte[] aad);

	byte[] decrypt(Envelope envelope, byte[] aad);

	record Envelope(String keyId, byte[] nonce, byte[] ciphertext) {
		public Envelope {
			if (keyId == null || !keyId.matches("[a-z0-9][a-z0-9_-]{0,31}")
					|| nonce == null || nonce.length != 12
					|| ciphertext == null || ciphertext.length < 16) {
				throw new IllegalArgumentException("invalid encrypted envelope");
			}
			nonce = nonce.clone();
			ciphertext = ciphertext.clone();
		}

		@Override
		public byte[] nonce() {
			return this.nonce.clone();
		}

		@Override
		public byte[] ciphertext() {
			return this.ciphertext.clone();
		}
	}
}
