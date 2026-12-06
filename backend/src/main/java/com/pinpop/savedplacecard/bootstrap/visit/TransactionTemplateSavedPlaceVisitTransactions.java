package com.pinpop.savedplacecard.bootstrap.visit;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Exact mutation/read transaction mechanism and closed failure classifier. */
public final class TransactionTemplateSavedPlaceVisitTransactions
		implements SavedPlaceVisitTransactionPort {

	private final TransactionTemplate mutations;

	private final TransactionTemplate reads;

	public TransactionTemplateSavedPlaceVisitTransactions(
			TransactionTemplate mutations, TransactionTemplate reads) {
		this.mutations = Objects.requireNonNull(mutations, "mutations");
		this.reads = Objects.requireNonNull(reads, "reads");
		if (mutations.isReadOnly()
				|| mutations.getIsolationLevel() != TransactionDefinition.ISOLATION_READ_COMMITTED
				|| mutations.getTimeout() != 3
				|| !reads.isReadOnly()
				|| reads.getIsolationLevel()
						!= TransactionDefinition.ISOLATION_REPEATABLE_READ
				|| reads.getTimeout() != 2) {
			throw new IllegalArgumentException("saved-place visit transaction settings are invalid");
		}
	}

	@Override
	public <T> T mutation(Supplier<T> work) {
		return execute(this.mutations, work);
	}

	@Override
	public <T> T read(Supplier<T> work) {
		return execute(this.reads, work);
	}

	private static <T> T execute(TransactionTemplate template, Supplier<T> work) {
		Objects.requireNonNull(work, "work");
		try {
			return Objects.requireNonNull(
					template.execute(status -> work.get()), "visit transaction result");
		}
		catch (RuntimeException failure) {
			Disposition disposition = classify(failure);
			if (disposition == null) {
				throw failure;
			}
			throw new Failure(disposition, failure);
		}
	}

	static Disposition classify(Throwable failure) {
		if (contains(failure, TransactionSystemException.class)) {
			return Disposition.OUTCOME_UNKNOWN;
		}
		Set<String> states = sqlStates(failure);
		if (states.contains("40001") || states.contains("40P01")) {
			return Disposition.KNOWN_ABORTED_RETRYABLE;
		}
		if (containsAny(failure,
				CannotCreateTransactionException.class,
				TransactionTimedOutException.class,
				QueryTimeoutException.class,
				TransientDataAccessResourceException.class,
				RecoverableDataAccessException.class,
				DataAccessResourceFailureException.class)
				|| states.stream().anyMatch(TransactionTemplateSavedPlaceVisitTransactions
						::availabilityState)) {
			return Disposition.TEMPORARILY_UNAVAILABLE;
		}
		if (contains(failure, DataAccessException.class)
				|| contains(failure, TransactionException.class)
				|| !states.isEmpty()) {
			return Disposition.INTERNAL;
		}
		return null;
	}

	private static boolean availabilityState(String state) {
		return state.startsWith("08") || state.equals("57014") || state.equals("57P01")
				|| state.equals("57P02") || state.equals("57P03") || state.equals("53300");
	}

	private static Set<String> sqlStates(Throwable failure) {
		Set<String> states = new java.util.LinkedHashSet<>();
		Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		Set<SQLException> seenSql = Collections.newSetFromMap(new IdentityHashMap<>());
		Throwable current = failure;
		while (current != null && seen.add(current)) {
			if (current instanceof SQLException sql) {
				SQLException next = sql;
				while (next != null && seenSql.add(next)) {
					if (next.getSQLState() != null) {
						states.add(next.getSQLState());
					}
					next = next.getNextException();
				}
			}
			current = current.getCause();
		}
		return states;
	}

	@SafeVarargs
	private static boolean containsAny(
			Throwable failure, Class<? extends Throwable>... types) {
		for (Class<? extends Throwable> type : types) {
			if (contains(failure, type)) {
				return true;
			}
		}
		return false;
	}

	private static boolean contains(Throwable failure, Class<? extends Throwable> type) {
		Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		Throwable current = failure;
		while (current != null && seen.add(current)) {
			if (type.isInstance(current)) {
				return true;
			}
			if (current instanceof SQLException sql) {
				SQLException next = sql.getNextException();
				while (next != null && seen.add(next)) {
					if (type.isInstance(next)) {
						return true;
					}
					next = next.getNextException();
				}
			}
			current = current.getCause();
		}
		return false;
	}
}
