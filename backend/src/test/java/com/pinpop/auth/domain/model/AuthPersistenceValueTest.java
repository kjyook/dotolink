package com.pinpop.auth.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AuthPersistenceValueTest {

	@Test
	void subjectLookupUsesTheFirstEightBytesAsTwoNetworkOrderSignedIntegers() {
		byte[] digest = new byte[32];
		digest[0] = (byte) 0x80;
		digest[3] = 0x01;
		digest[4] = 0x7f;
		digest[7] = 0x01;

		SubjectLookup lookup = new SubjectLookup(SubjectLookup.KEY_ID, digest);

		assertThat(lookup.advisoryLockKey().first()).isEqualTo(0x80000001);
		assertThat(lookup.advisoryLockKey().second()).isEqualTo(0x7f000001);
	}

	@Test
	void secretByteRecordsDefensivelyCopyInputsAndOutputs() {
		byte[] digest = new byte[32];
		byte[] nonce = new byte[12];
		byte[] ciphertext = new byte[16];
		SubjectLookup lookup = new SubjectLookup(SubjectLookup.KEY_ID, digest);
		EncryptedValue encrypted = new EncryptedValue("pii-v1", nonce, ciphertext);

		digest[0] = 1;
		nonce[0] = 1;
		ciphertext[0] = 1;
		assertThat(lookup.hmac()).containsOnly(0);
		assertThat(encrypted.nonce()).containsOnly(0);
		assertThat(encrypted.ciphertext()).containsOnly(0);

		lookup.hmac()[1] = 1;
		encrypted.nonce()[1] = 1;
		encrypted.ciphertext()[1] = 1;
		assertThat(lookup.hmac()).containsOnly(0);
		assertThat(encrypted.nonce()).containsOnly(0);
		assertThat(encrypted.ciphertext()).containsOnly(0);
	}
}
