package com.pinpop.savedplacecard.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardCommittedReplayPort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.infrastructure.persistence.HmacSavedPlaceCardV3ReplayVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CommittedV3SavedPlaceReplayTest {

	private static final UUID OWNER =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
	private static final UUID CARD =
			UUID.fromString("22890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
	private static final UUID PROVIDER =
			UUID.fromString("32890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
	private static final SavePlaceCardBatchCommand COMMAND = new SavePlaceCardBatchCommand(
			OWNER, "owner-bound-v3-proof", List.of("kc-1-1"),
			"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	@Test
	void exactCommittedReplayReturnsRecordedResponseBeforeProofRightsAndWrites() {
		AtomicInteger proofCalls = new AtomicInteger();
		AtomicInteger writes = new AtomicInteger();
		AtomicInteger enrichment = new AtomicInteger();
		SavedPlaceCardV3ReplayVerifierPort verifier = verifier();
		var binding = verifier.bind(input(COMMAND));
		var recorded = recorded();
		SavedPlaceCardCommittedReplayPort committed = (owner, digest, count) ->
				new SavedPlaceCardCommittedReplayPort.V3(
						binding.keyId(), binding.verifier(), recorded, true);
		var useCase = new TransactionalSavedPlaceCardBatchUseCase(
				new SavedPlaceCardVerificationService(command -> {
					proofCalls.incrementAndGet();
					throw new AssertionError("proof must not be opened for committed replay");
				}),
				(batch, ids) -> {
					writes.incrementAndGet();
					throw new AssertionError("committed replay must not write");
				},
				new TransactionTemplate(transactionManager()),
				command -> {
					enrichment.incrementAndGet();
					throw new AssertionError("committed replay must not schedule enrichment");
				}, committed, verifier, () -> false);

		SavePlaceCardBatchResult result = useCase.save(COMMAND);

		assertThat(result).isEqualTo(new SavePlaceCardBatchResult.Saved(List.of(
				new SavePlaceCardBatchResult.Item(
						0, CARD, SavePlaceCardBatchResult.Outcome.CREATED, 1))));
		assertThat(proofCalls).hasValue(0);
		assertThat(writes).hasValue(0);
		assertThat(enrichment).hasValue(0);
	}

	@Test
	void changedOrIncompleteCommittedReplayFailsBeforeProof() {
		AtomicInteger proofCalls = new AtomicInteger();
		SavedPlaceCardV3ReplayVerifierPort verifier = verifier();
		var binding = verifier.bind(input(COMMAND));
		var verification = new SavedPlaceCardVerificationService(command -> {
			proofCalls.incrementAndGet();
			return handoff();
		});
		var changed = useCase(verification, verifier, (owner, digest, count) ->
				new SavedPlaceCardCommittedReplayPort.V3(
						binding.keyId(), binding.verifier(), recorded(), true));
		var incomplete = useCase(verification, verifier, (owner, digest, count) ->
				new SavedPlaceCardCommittedReplayPort.V3(
						binding.keyId(), binding.verifier(), null, false));

		SavePlaceCardBatchCommand changedProof = new SavePlaceCardBatchCommand(
				OWNER, "different-proof", COMMAND.selectedCandidateIds(), COMMAND.idempotencyKey());
		assertThat(changed.save(changedProof)).isEqualTo(new SavePlaceCardBatchResult.Failed(
				SavePlaceCardBatchResult.Reason.IDEMPOTENCY_CONFLICT));
		assertThat(incomplete.save(COMMAND)).isEqualTo(new SavePlaceCardBatchResult.Failed(
				SavePlaceCardBatchResult.Reason.INTERNAL_RETRYABLE));
		assertThat(proofCalls).hasValue(0);
	}

	@Test
	void uncommittedOwnerBoundV3StillRequiresCurrentRetentionRights() {
		AtomicInteger writes = new AtomicInteger();
		var useCase = new TransactionalSavedPlaceCardBatchUseCase(
				new SavedPlaceCardVerificationService(command -> handoff()),
				(batch, ids) -> {
					writes.incrementAndGet();
					return recorded();
				}, new TransactionTemplate(transactionManager()),
				ignored -> com.pinpop.placeenrichment.application.port.in.scheduling
						.SchedulePlaceEnrichmentUseCase.ScheduleResult.none(),
				(owner, digest, count) -> new SavedPlaceCardCommittedReplayPort.Missing(),
				verifier(), () -> false);

		assertThat(useCase.save(COMMAND)).isEqualTo(new SavePlaceCardBatchResult.Failed(
				SavePlaceCardBatchResult.Reason.UNAVAILABLE));
		assertThat(writes).hasValue(0);
	}

	private static TransactionalSavedPlaceCardBatchUseCase useCase(
			SavedPlaceCardVerificationService verification,
			SavedPlaceCardV3ReplayVerifierPort verifier,
			SavedPlaceCardCommittedReplayPort committed) {
		return new TransactionalSavedPlaceCardBatchUseCase(
				verification, (batch, ids) -> recorded(),
				new TransactionTemplate(transactionManager()),
				ignored -> com.pinpop.placeenrichment.application.port.in.scheduling
						.SchedulePlaceEnrichmentUseCase.ScheduleResult.none(),
				committed, verifier, () -> true);
	}

	private static SavedPlaceCardV3ReplayVerifierPort verifier() {
		byte[] key = "0123456789abcdef0123456789abcdef"
				.getBytes(StandardCharsets.US_ASCII);
		return new HmacSavedPlaceCardV3ReplayVerifier(
				"active=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key));
	}

	private static SavedPlaceCardV3ReplayVerifierPort.Input input(
			SavePlaceCardBatchCommand command) {
		return new SavedPlaceCardV3ReplayVerifierPort.Input(
				command.ownerId(), command.idempotencyKey(), command.saveProof(),
				command.selectedCandidateIds());
	}

	private static SavedPlaceCardPersistenceResult recorded() {
		return new SavedPlaceCardPersistenceResult(
				SavedPlaceCardPersistenceResult.Admission.REPLAY,
				List.of(new SavedPlaceCardPersistenceResult.Item(0, CARD, PROVIDER,
						SavedPlaceCardPersistenceResult.Outcome.CREATED, 1)));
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
						"https://place.map.kakao.com/987654321", 1, "VERIFIED")),
				null, 3);
	}

	private static PlatformTransactionManager transactionManager() {
		return new PlatformTransactionManager() {
			@Override
			public TransactionStatus getTransaction(TransactionDefinition definition) {
				return new SimpleTransactionStatus();
			}
			@Override public void commit(TransactionStatus status) { }
			@Override public void rollback(TransactionStatus status) { }
		};
	}
}
