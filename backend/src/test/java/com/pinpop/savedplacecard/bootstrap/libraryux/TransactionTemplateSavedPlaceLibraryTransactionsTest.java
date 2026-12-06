package com.pinpop.savedplacecard.bootstrap.libraryux;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;

import com.pinpop.savedplacecard.application.port.out.libraryux
		.SavedPlaceLibraryTransactions.FailureKind;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.TransactionSystemException;

class TransactionTemplateSavedPlaceLibraryTransactionsTest {

	@Test
	void classifiesOnlyTheApprovedTransientAndCompletionFailuresAsUnavailable() {
		assertThat(TransactionTemplateSavedPlaceLibraryTransactions.classify(
				new QueryTimeoutException("timeout")))
				.isEqualTo(FailureKind.TEMPORARILY_UNAVAILABLE);
		assertThat(TransactionTemplateSavedPlaceLibraryTransactions.classify(
				new TransactionSystemException("ambiguous completion")))
				.isEqualTo(FailureKind.TEMPORARILY_UNAVAILABLE);
		assertThat(TransactionTemplateSavedPlaceLibraryTransactions.classify(
				new UncategorizedSQLException("serialization", "sql",
						new SQLException("retry", "40001"))))
				.isEqualTo(FailureKind.TEMPORARILY_UNAVAILABLE);
	}

	@Test
	void classifiesCatalogIntegrityAndUnknownRuntimeFailuresAsInternal() {
		assertThat(TransactionTemplateSavedPlaceLibraryTransactions.classify(
				new DataIntegrityViolationException("constraint")))
				.isEqualTo(FailureKind.INTERNAL);
		assertThat(TransactionTemplateSavedPlaceLibraryTransactions.classify(
				new UncategorizedSQLException("catalog", "sql",
						new SQLException("missing", "42P01"))))
				.isEqualTo(FailureKind.INTERNAL);
		assertThat(TransactionTemplateSavedPlaceLibraryTransactions.classify(
				new IllegalStateException("invariant"))).isNull();
	}
}
