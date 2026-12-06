package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;

import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryFailure.Kind;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.HeuristicCompletionException;
import org.springframework.transaction.UnexpectedRollbackException;

class TransactionTemplateSavedPlaceLibraryReadTransactionTest {

	@Test
	void classifiesOnlyTheApprovedAvailabilityFamiliesAsRetryable() {
		assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(
				new TransactionSystemException("completion")))
				.isEqualTo(Kind.TEMPORARILY_UNAVAILABLE);
		assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(
				new UnexpectedRollbackException("completion")))
				.isEqualTo(Kind.TEMPORARILY_UNAVAILABLE);
		assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(
				new HeuristicCompletionException(
						HeuristicCompletionException.STATE_UNKNOWN, null)))
				.isEqualTo(Kind.TEMPORARILY_UNAVAILABLE);
		assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(
				new QueryTimeoutException("timeout")))
				.isEqualTo(Kind.TEMPORARILY_UNAVAILABLE);
		for (RuntimeException failure : new RuntimeException[] {
			new CannotCreateTransactionException("cannot create"),
			new TransactionTimedOutException("transaction timeout"),
			new TransientDataAccessResourceException("transient resource"),
			new RecoverableDataAccessException("recoverable resource"),
			new DataAccessResourceFailureException("resource unavailable") }) {
			assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(failure))
					.as(failure.getClass().getSimpleName())
					.isEqualTo(Kind.TEMPORARILY_UNAVAILABLE);
		}
		for (String state : new String[] {
				"40001", "40P01", "08006", "57014", "57P01", "57P02", "57P03", "53300" }) {
			assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(
					new RuntimeException(new SQLException("closed", state)))).as(state)
					.isEqualTo(Kind.TEMPORARILY_UNAVAILABLE);
		}
		SQLException first = new SQLException("first", "42601");
		first.setNextException(new SQLException("connection", "08006"));
		assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(first))
				.isEqualTo(Kind.TEMPORARILY_UNAVAILABLE);
	}

	@Test
	void treatsGrammarIntegrityAndOtherSqlFailuresAsInternalInvariants() {
		assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(
				new DataIntegrityViolationException("shape"))).isEqualTo(Kind.INVARIANT);
		assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(
				new BadSqlGrammarException("query", "select", new SQLException("bad", "42601"))))
				.isEqualTo(Kind.INVARIANT);
		assertThat(TransactionTemplateSavedPlaceLibraryReadTransaction.classify(
				new IllegalStateException("application invariant"))).isNull();
	}
}
