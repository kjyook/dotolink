package com.pinpop.auth.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.function.Supplier;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;

import org.junit.jupiter.api.Test;

class AuthCryptoSentinelVerifierTest {

	@Test
	void verifiesThePersistedSentinelInsideTheOwnedTransactionBoundary() {
		AuthPersistencePort persistence = mock(AuthPersistencePort.class);
		AuthCryptoPort crypto = mock(AuthCryptoPort.class);
		byte[] sentinel = new byte[32];
		when(crypto.subjectLookupSentinel()).thenReturn(sentinel);
		when(persistence.ensureAndReadSubjectLookupSentinel(sentinel)).thenReturn(sentinel.clone());
		when(crypto.constantTimeEquals(any(), any())).thenReturn(true);

		new AuthCryptoSentinelVerifier(directTransactions(), persistence, crypto).verify();

		verify(persistence).ensureAndReadSubjectLookupSentinel(sentinel);
	}

	@Test
	void mismatchFailsClosed() {
		AuthPersistencePort persistence = mock(AuthPersistencePort.class);
		AuthCryptoPort crypto = mock(AuthCryptoPort.class);
		byte[] expected = new byte[32];
		byte[] stored = new byte[32];
		stored[0] = 1;
		when(crypto.subjectLookupSentinel()).thenReturn(expected);
		when(persistence.ensureAndReadSubjectLookupSentinel(expected)).thenReturn(stored);
		when(crypto.constantTimeEquals(expected, stored)).thenReturn(false);

		assertThatThrownBy(() -> new AuthCryptoSentinelVerifier(
				directTransactions(), persistence, crypto).verify())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("does not match");
	}

	private static AuthTransactionPort directTransactions() {
		return new AuthTransactionPort() {
			@Override
			public <T> T required(Supplier<T> action) {
				return action.get();
			}

			@Override
			public void required(Runnable action) {
				action.run();
			}
		};
	}
}
