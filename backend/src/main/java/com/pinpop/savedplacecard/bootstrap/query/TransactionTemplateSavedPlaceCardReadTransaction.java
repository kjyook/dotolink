package com.pinpop.savedplacecard.bootstrap.query;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.DetailRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.DetailV2Record;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardReadTransactionPort;

import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Applies the approved transaction only after request-local cursor validation has succeeded. */
public final class TransactionTemplateSavedPlaceCardReadTransaction
		implements SavedPlaceCardReadTransactionPort {

	private final TransactionTemplate transactions;

	public TransactionTemplateSavedPlaceCardReadTransaction(TransactionTemplate transactions) {
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		if (!transactions.isReadOnly()
				|| transactions.getIsolationLevel()
						!= TransactionDefinition.ISOLATION_REPEATABLE_READ
				|| transactions.getTimeout() != 2) {
			throw new IllegalArgumentException(
					"saved-place query transaction must be read-only repeatable-read with 2s timeout");
		}
	}

	@Override
	public Optional<DetailRecord> detail(Supplier<Optional<DetailRecord>> read) {
		return execute(read);
	}

	@Override
	public Optional<DetailV2Record> detailV2(Supplier<Optional<DetailV2Record>> read) {
		return execute(read);
	}

	@Override
	public List<ListRecord> list(Supplier<List<ListRecord>> read) {
		return execute(read);
	}

	private <T> T execute(Supplier<T> read) {
		Objects.requireNonNull(read, "read");
		try {
			return Objects.requireNonNull(
					this.transactions.execute(status -> read.get()), "transaction result");
		}
		catch (TransactionException failure) {
			throw new SavedPlaceCardQueryFailure(
					SavedPlaceCardQueryFailure.Kind.TEMPORARILY_UNAVAILABLE, failure);
		}
	}

    @Override public Optional<com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV3QueryRepository.DetailRecord> detailV3(
            Supplier<Optional<com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV3QueryRepository.DetailRecord>> read) {
        return execute(read);
    }
}
