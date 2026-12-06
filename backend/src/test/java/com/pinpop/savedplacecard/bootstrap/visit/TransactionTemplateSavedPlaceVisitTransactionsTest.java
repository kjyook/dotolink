package com.pinpop.savedplacecard.bootstrap.visit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;

import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;

class TransactionTemplateSavedPlaceVisitTransactionsTest {

	@Test
	void classifiesCompleteCauseAndNextExceptionChainsByExactPriority() {
		SQLException outer = new SQLException("outer", "23505");
		outer.setNextException(new SQLException("deadlock", "40P01"));
		assertThat(TransactionTemplateSavedPlaceVisitTransactions.classify(
				new IllegalStateException(outer)))
				.isEqualTo(SavedPlaceVisitTransactionPort.Disposition.KNOWN_ABORTED_RETRYABLE);
		assertThat(TransactionTemplateSavedPlaceVisitTransactions.classify(
				new TransactionSystemException("completion", outer)))
				.isEqualTo(SavedPlaceVisitTransactionPort.Disposition.OUTCOME_UNKNOWN);
		assertThat(TransactionTemplateSavedPlaceVisitTransactions.classify(
				new DataAccessResourceFailureException(
						"down", new SQLException("connection", "08006"))))
				.isEqualTo(SavedPlaceVisitTransactionPort.Disposition.TEMPORARILY_UNAVAILABLE);
		assertThat(TransactionTemplateSavedPlaceVisitTransactions.classify(
				new IllegalStateException(new SQLException("integrity", "23505"))))
				.isEqualTo(SavedPlaceVisitTransactionPort.Disposition.INTERNAL);
		assertThat(TransactionTemplateSavedPlaceVisitTransactions.classify(
				new IllegalArgumentException("business"))).isNull();
	}

	@Test
	void rejectsAnyTransactionTemplateOutsideTheExactMutationAndReadContract() {
		DataSourceTransactionManager manager = new DataSourceTransactionManager(
				new DriverManagerDataSource());
		TransactionTemplate mutations = new TransactionTemplate(manager);
		mutations.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		mutations.setTimeout(3);
		TransactionTemplate reads = new TransactionTemplate(manager);
		reads.setReadOnly(true);
		reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		reads.setTimeout(2);

		assertThat(new TransactionTemplateSavedPlaceVisitTransactions(mutations, reads))
				.isNotNull();
		reads.setTimeout(3);
		assertThatThrownBy(() ->
				new TransactionTemplateSavedPlaceVisitTransactions(mutations, reads))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
