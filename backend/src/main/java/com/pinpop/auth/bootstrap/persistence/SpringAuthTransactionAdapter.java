package com.pinpop.auth.bootstrap.persistence;

import java.util.function.Supplier;

import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;

import org.springframework.transaction.support.TransactionTemplate;

/** Bootstrap-owned transaction mechanism; persistence and application stay mechanism-free. */
final class SpringAuthTransactionAdapter implements AuthTransactionPort {

	private final TransactionTemplate transactions;

	SpringAuthTransactionAdapter(TransactionTemplate transactions) {
		this.transactions = transactions;
	}

	@Override
	public <T> T required(Supplier<T> action) {
		return this.transactions.execute(status -> action.get());
	}

	@Override
	public void required(Runnable action) {
		this.transactions.executeWithoutResult(status -> action.run());
	}
}
