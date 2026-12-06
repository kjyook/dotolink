package com.pinpop.savedplacecard.bootstrap.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRecord;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class TransactionTemplateSavedPlaceCardReadTransactionTest {

	@Test
	void appliesReadOnlyRepeatableReadTwoSecondBoundaryToRepositoryRead() {
		AtomicReference<TransactionDefinition> captured = new AtomicReference<>();
		TransactionTemplateSavedPlaceCardReadTransaction reads =
				new TransactionTemplateSavedPlaceCardReadTransaction(exactTemplate(captured));

		assertThat(reads.list(List::<ListRecord>of)).isEmpty();
		assertThat(captured.get().isReadOnly()).isTrue();
		assertThat(captured.get().getIsolationLevel())
				.isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		assertThat(captured.get().getTimeout()).isEqualTo(2);
	}

	@Test
	void rejectsAnyWeakerTransactionTemplate() {
		TransactionTemplate template = new TransactionTemplate(noopTransactionManager(null));
		assertThatThrownBy(() ->
				new TransactionTemplateSavedPlaceCardReadTransaction(template))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("read-only repeatable-read");
	}

	private static TransactionTemplate exactTemplate(
			AtomicReference<TransactionDefinition> captured) {
		TransactionTemplate template = new TransactionTemplate(noopTransactionManager(captured));
		template.setReadOnly(true);
		template.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		template.setTimeout(2);
		return template;
	}

	private static PlatformTransactionManager noopTransactionManager(
			AtomicReference<TransactionDefinition> captured) {
		return new PlatformTransactionManager() {
			@Override
			public TransactionStatus getTransaction(TransactionDefinition definition) {
				if (captured != null) {
					captured.set(definition);
				}
				return new SimpleTransactionStatus();
			}

			@Override
			public void commit(TransactionStatus status) {
			}

			@Override
			public void rollback(TransactionStatus status) {
			}
		};
	}
}
