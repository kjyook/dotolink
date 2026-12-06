package com.pinpop.paidadmission.infrastructure.persistence;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import org.springframework.transaction.support.TransactionTemplate;

/** Bootstrap-selected transaction boundary that preserves a commit-unknown outcome. */
public final class TransactionalPaidProviderBudget implements PaidProviderBudget {
	private final PaidProviderBudget delegate;
	private final TransactionTemplate transactions;

	public TransactionalPaidProviderBudget(PaidProviderBudget delegate,
			TransactionTemplate transactions) {
		this.delegate = Objects.requireNonNull(delegate, "delegate");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
	}

	@Override
	public Reservation reserve(Vector vector) {
		AtomicBoolean acceptedCallbackCompleted = new AtomicBoolean();
		try {
			return Objects.requireNonNull(this.transactions.execute(status -> {
				Reservation result = this.delegate.reserve(vector);
				if (result.accepted()) acceptedCallbackCompleted.set(true);
				return result;
			}));
		}
		catch (RuntimeException failure) {
			if (acceptedCallbackCompleted.get()) {
				throw new CommitUnknownException(failure);
			}
			if (failure instanceof IllegalStateException) throw failure;
			throw new UnavailableException(failure);
		}
	}
}
