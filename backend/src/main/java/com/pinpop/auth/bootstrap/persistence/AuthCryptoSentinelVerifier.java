package com.pinpop.auth.bootstrap.persistence;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;

/** Initializes an empty DB once, then always constant-time verifies the immutable lookup key. */
public final class AuthCryptoSentinelVerifier {

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthCryptoPort crypto;

	public AuthCryptoSentinelVerifier(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthCryptoPort crypto) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.crypto = crypto;
	}

	public void verify() {
		this.transactions.required(() -> {
			byte[] expected = this.crypto.subjectLookupSentinel();
			byte[] stored = this.persistence.ensureAndReadSubjectLookupSentinel(expected);
			if (!this.crypto.constantTimeEquals(expected, stored)) {
				throw new IllegalStateException("subject lookup key does not match persisted auth data");
			}
		});
	}
}
