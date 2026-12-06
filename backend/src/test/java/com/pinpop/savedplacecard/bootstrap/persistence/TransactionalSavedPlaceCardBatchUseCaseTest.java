package com.pinpop.savedplacecard.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Failed;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Reason;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Saved;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure.Kind;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistencePort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult.Admission;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult.Item;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult.Outcome;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class TransactionalSavedPlaceCardBatchUseCaseTest {

	private static final UUID OWNER =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final SavePlaceCardBatchCommand COMMAND = new SavePlaceCardBatchCommand(
			OWNER, "proof", List.of("kc-1-1"),
			"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

    @Test void naverCutoverRejectsAnOtherwiseVerifiedKakaoProofWithoutPersistenceOrEnrichment() {
        var writes=new AtomicInteger();var useCase=useCase((batch,ids)->{writes.incrementAndGet();throw new AssertionError("cutover must not write");}).withLegacyProviderWrites(()->false);
        assertThat(useCase.save(COMMAND)).isEqualTo(new Failed(Reason.PROOF_INVALID));assertThat(writes).hasValue(0);
    }

	@Test
	void retriesOnlyAllowedSqlStatesAtMostThreeTimesWithTheSameIdentifiers() {
		AtomicInteger attempts = new AtomicInteger();
		List<SavedPlaceCardPersistenceIds> identifiers = new ArrayList<>();
		SavedPlaceCardPersistencePort persistence = (batch, ids) -> {
			identifiers.add(ids);
			if (attempts.incrementAndGet() < 3) {
				throw new RuntimeException(new SQLException("redacted", "40001"));
			}
			return new SavedPlaceCardPersistenceResult(Admission.FIRST_EXECUTION, List.of(new Item(
					0, UUID.fromString("22890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
					UUID.fromString("32890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
					Outcome.CREATED, 1)));
		};
		TransactionalSavedPlaceCardBatchUseCase useCase = useCase(persistence);

		SavePlaceCardBatchResult result = useCase.save(COMMAND);

		assertThat(result).isInstanceOf(Saved.class);
		assertThat(attempts).hasValue(3);
		assertThat(identifiers).hasSize(3)
				.allSatisfy(ids -> assertThat(ids).isEqualTo(identifiers.getFirst()));
	}

	@Test
	void passesExplicitAdmissionAndProviderIdentityToSchedulingInsideTransaction() {
		UUID providerPlaceId =
				UUID.fromString("32890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
		AtomicReference<SchedulePlaceEnrichmentUseCase.ScheduleCommand> captured =
				new AtomicReference<>();
		SavedPlaceCardPersistencePort persistence = (batch, ids) ->
				new SavedPlaceCardPersistenceResult(Admission.FIRST_EXECUTION, List.of(
						new Item(0,
								UUID.fromString("22890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
								providerPlaceId, Outcome.SOURCE_ATTACHED, 2)));
		SavedPlaceCardVerificationService verification =
				new SavedPlaceCardVerificationService(command -> handoff());
		TransactionalSavedPlaceCardBatchUseCase useCase =
				new TransactionalSavedPlaceCardBatchUseCase(
						verification, persistence,
						new TransactionTemplate(transactionManager()), command -> {
							captured.set(command);
							return new SchedulePlaceEnrichmentUseCase.ScheduleResult(1, 1, 0);
						});

		assertThat(useCase.save(COMMAND)).isInstanceOf(Saved.class);
		assertThat(captured.get().admission())
				.isEqualTo(SchedulePlaceEnrichmentUseCase.Admission.FIRST_EXECUTION);
		assertThat(captured.get().items()).singleElement().satisfies(item -> {
			assertThat(item.providerPlaceId()).isEqualTo(providerPlaceId);
			assertThat(item.outcome())
					.isEqualTo(SchedulePlaceEnrichmentUseCase.Outcome.SOURCE_ATTACHED);
		});
	}

	@Test
	void exhaustsAfterThreeRetryableFailuresAndDoesNotRetryOtherSqlStates() {
		AtomicInteger retryableAttempts = new AtomicInteger();
		TransactionalSavedPlaceCardBatchUseCase retryable = useCase((batch, ids) -> {
			retryableAttempts.incrementAndGet();
			throw new RuntimeException(new SQLException("redacted", "40P01"));
		});
		AtomicInteger otherAttempts = new AtomicInteger();
		TransactionalSavedPlaceCardBatchUseCase other = useCase((batch, ids) -> {
			otherAttempts.incrementAndGet();
			throw new RuntimeException(new SQLException("redacted", "23505"));
		});

		assertThat(retryable.save(COMMAND))
				.isEqualTo(new Failed(Reason.INTERNAL_RETRYABLE));
		assertThat(other.save(COMMAND))
				.isEqualTo(new Failed(Reason.INTERNAL_RETRYABLE));
		assertThat(retryableAttempts).hasValue(3);
		assertThat(otherAttempts).hasValue(1);
	}

	@Test
	void applicationFailuresNeverEnterTheOuterRetryLoop() {
		AtomicInteger attempts = new AtomicInteger();
		TransactionalSavedPlaceCardBatchUseCase conflict = useCase((batch, ids) -> {
			attempts.incrementAndGet();
			throw new SavedPlaceCardPersistenceFailure(Kind.IDEMPOTENCY_CONFLICT);
		});

		assertThat(conflict.save(COMMAND))
				.isEqualTo(new Failed(Reason.IDEMPOTENCY_CONFLICT));
		assertThat(attempts).hasValue(1);
	}

	private static TransactionalSavedPlaceCardBatchUseCase useCase(
			SavedPlaceCardPersistencePort persistence) {
		SavedPlaceCardVerificationService verification =
				new SavedPlaceCardVerificationService(command -> handoff());
		return new TransactionalSavedPlaceCardBatchUseCase(
				verification, persistence, new TransactionTemplate(transactionManager()));
	}

	private static PlatformTransactionManager transactionManager() {
		return new PlatformTransactionManager() {
			@Override
			public TransactionStatus getTransaction(TransactionDefinition definition) {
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

	private static VerifiedPlaceSaveHandoff handoff() {
		return new VerifiedPlaceSaveHandoff(
				"request-1", 1_700_000_000L, 1_700_000_900L, 1_700_000_000L, 1,
				new VerifiedPlaceSaveHandoff.Source(
						"https://www.instagram.com/p/ABC123/", "INSTAGRAM", "POST", null),
				List.of(new VerifiedPlaceSaveHandoff.SelectedCandidate(
						"place-context-1", "Caption", "kc-1-1", "KAKAO", "987654321",
						"PinPop Cafe", "Cafe", "CE7", "Cafe", null, "Seoul 1", "Road 1",
						new BigDecimal("127.000000000000000"),
						new BigDecimal("37.500000000000000"),
						"https://place.map.kakao.com/987654321", 1, "VERIFIED")));
	}
}
