package com.pinpop.savedplacecard.bootstrap.persistence;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.*;
import com.pinpop.savedplacecard.application.port.out.*;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.domain.*;
import com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase;
import org.springframework.transaction.support.TransactionTemplate;

/** One atomic mixed batch, with committed replay checked before feature/proof expiry. */
public final class TransactionalMixedPlaceCardBatchUseCase implements SaveMixedPlaceCardBatchUseCase {
    private com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase activities = com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled();
    private java.util.function.Consumer<java.util.UUID> prepareSourceOwner = ignored -> {};
    public TransactionalMixedPlaceCardBatchUseCase withMyHomeActivities(com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase activities,
            java.util.function.Consumer<java.util.UUID> prepareSourceOwner) {
        this.activities = java.util.Objects.requireNonNull(activities); this.prepareSourceOwner = java.util.Objects.requireNonNull(prepareSourceOwner); return this;
    }
    private final SavedPlaceCardVerificationService verification;
    private final SavedPlaceCardPersistencePort persistence;
    private final SavedPlaceCardCommittedReplayPort replay;
    private final SavedPlaceCardV3ReplayVerifierPort verifier;
    private final TransactionTemplate transactions;
    private final BooleanSupplier enabled, retention;
    private BooleanSupplier legacyProviderWrites=()->true;
    public TransactionalMixedPlaceCardBatchUseCase withLegacyProviderWrites(BooleanSupplier allowed){this.legacyProviderWrites=java.util.Objects.requireNonNull(allowed);return this;}
    private boolean permitsLegacyProviderWrite(){try{return legacyProviderWrites.getAsBoolean();}catch(RuntimeException unavailable){return false;}}
    private BooleanSupplier sourceInformationEnabled = () -> false;
    public TransactionalMixedPlaceCardBatchUseCase withSourceInformationSelection(BooleanSupplier enabled) {
        this.sourceInformationEnabled = java.util.Objects.requireNonNull(enabled); return this;
    }
    private final CheckExtractionSelectionAuthorityUseCase authority;
    private final SchedulePlaceEnrichmentUseCase enrichment;
    public TransactionalMixedPlaceCardBatchUseCase(SavedPlaceCardVerificationService verification,
            SavedPlaceCardPersistencePort persistence, SavedPlaceCardCommittedReplayPort replay,
            SavedPlaceCardV3ReplayVerifierPort verifier, TransactionTemplate transactions,
            BooleanSupplier enabled, BooleanSupplier retention, CheckExtractionSelectionAuthorityUseCase authority,
            SchedulePlaceEnrichmentUseCase enrichment) {
        this.verification=verification; this.persistence=persistence; this.replay=replay; this.verifier=verifier;
        this.transactions=transactions; this.enabled=enabled; this.retention=retention; this.authority=authority; this.enrichment=enrichment;
    }
    @Override public SavePlaceCardBatchResult save(Command command) {
        try { return execute(command); }
        catch (IllegalArgumentException invalid) { return new Failed(Reason.REQUEST_INVALID); }
        catch (RuntimeException failure) { return new Failed(Reason.INTERNAL_RETRYABLE); }
    }
    private SavePlaceCardBatchResult execute(Command c) {
        if (c.ownerId() == null || c.selections().isEmpty() || c.selections().size() > 10
                || !c.idempotencyKey().matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))
            return new Failed(Reason.REQUEST_INVALID);
        var source = new SavedPlaceCardBatch.Source(c.url(), "INSTAGRAM", "UNKNOWN", null);
        var candidateIds = new ArrayList<String>();
        var identities = new HashSet<String>();
        var slots = new ArrayList<String>();
        slots.add(c.url()); slots.add(c.saveProof() == null ? "NO_PROOF" : "PROOF");
        slots.add(Integer.toString(c.selections().size()));
        boolean hasPrivate = false;
        for (var selection : c.selections()) {
            if (selection instanceof Kakao kakao) {
                if (kakao.candidateId() == null || kakao.candidateId().isBlank()
                        || kakao.candidateId().length() > 256 || !identities.add("k:" + kakao.candidateId())) return new Failed(Reason.REQUEST_INVALID);
                candidateIds.add(kakao.candidateId()); slots.add("KAKAO_VERIFIED"); slots.add(kakao.candidateId());
                var choice = kakao.sourceInformationChoice();
                if (choice == null) return new Failed(Reason.REQUEST_INVALID);
                slots.add(choice.expectedCardId() == null ? null : choice.expectedCardId().toString());
                slots.add(choice.expectedRevision() == null ? null : choice.expectedRevision().toString());
                slots.add(choice.decision().name());
            } else {
                var place = ((PrivatePlace) selection).place();
                if (place == null || !identities.add("p:" + place.draftId())) return new Failed(Reason.REQUEST_INVALID);
                hasPrivate = true;
                slots.add("USER_CONFIRMED"); slots.add(place.draftId().toString()); slots.add(place.name()); slots.add(place.address());
                slots.add(place.longitude()); slots.add(place.latitude()); slots.add(place.note());
            }
        }
        if (candidateIds.isEmpty() != (c.saveProof() == null)) return new Failed(Reason.REQUEST_INVALID);
        var input = new SavedPlaceCardV3ReplayVerifierPort.Input(c.ownerId(), c.idempotencyKey(),
                c.saveProof() == null ? "" : c.saveProof(), candidateIds, 4, slots);
        var idempotency = CanonicalSavedPlaceDigests.idempotency(c.idempotencyKey());
        var previous = replay.find(c.ownerId(), idempotency, c.selections().size());
        if (previous instanceof SavedPlaceCardCommittedReplayPort.V3 committed) {
            if (!verifier.matches(committed.keyId(), committed.verifier(), input)) return new Failed(Reason.IDEMPOTENCY_CONFLICT);
            return committed.complete() && committed.result() != null
                ? TransactionalSavedPlaceCardBatchUseCase.inbound(committed.result()) : new Failed(Reason.INTERNAL_RETRYABLE);
        }
        if (previous instanceof SavedPlaceCardCommittedReplayPort.Legacy) return new Failed(Reason.IDEMPOTENCY_CONFLICT);
        if(hasPrivate&&!c.privateMutationAllowed())return new Failed(Reason.REQUEST_INVALID);
        boolean hasKakao=c.selections().stream().anyMatch(Kakao.class::isInstance);
        if(hasKakao&&!permitsLegacyProviderWrite())return new Failed(Reason.PROOF_INVALID);
        if (!verifier.available() || hasPrivate && !enabled.getAsBoolean()
                || !candidateIds.isEmpty() && !sourceInformationEnabled.getAsBoolean()) return new Failed(Reason.UNAVAILABLE);
        requireTime(c);
        SavedPlaceCardVerificationService.Verification.Verified verified = null;
        if (!candidateIds.isEmpty()) {
            var decision = verification.verify(new SavePlaceCardBatchCommand(c.ownerId(), c.saveProof(), candidateIds, c.idempotencyKey()), true);
            if (decision instanceof SavedPlaceCardVerificationService.Verification.Rejected rejected) return new Failed(rejected.reason());
            verified = (SavedPlaceCardVerificationService.Verification.Verified) decision;
            if (!verified.batch().source().normalizedUrl().equals(c.url())) return new Failed(Reason.PROOF_INVALID);
            if (verified.ownerBoundV3() && !retention.getAsBoolean()) return new Failed(Reason.UNAVAILABLE);
            source = verified.batch().source();
        }
        var selections = new ArrayList<SavedPlaceCardBatch.Selection>();
        var choices = new java.util.HashMap<Integer, SourceInformationChoice>();
        int providerOrdinal = 0;
        for (var selection : c.selections()) {
            int ordinal = selections.size();
            if (selection instanceof Kakao kakao) choices.put(ordinal, kakao.sourceInformationChoice());
            selections.add(selection instanceof PrivatePlace privatePlace
                ? SavedPlaceCardBatch.Selection.userConfirmed(ordinal, privatePlace.place())
                : verified.batch().selections().get(providerOrdinal++).withOrdinal(ordinal));
        }
        var binding = verifier.bind(input);
        var batch = new SavedPlaceCardBatch(c.ownerId(), source, selections, idempotency, binding.verifier(), null, true, choices);
        var ids = TransactionalSavedPlaceCardBatchUseCase.identifiers(batch);
        final var verifiedBatch = verified;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                requireTime(c);
                var transaction = new TransactionTemplate(transactions.getTransactionManager(), transactions);
                transaction.setTimeout(Math.max(1, (int) Math.ceil((c.deadlineNanos() - System.nanoTime()) / 1_000_000_000.0)));
                var saved = transaction.execute(status -> {
                    requireTime(c);
                    if(hasKakao&&!permitsLegacyProviderWrite())throw new RightsChanged();
                    activities.prepareOwner(c.ownerId());
                    prepareSourceOwner.accept(c.ownerId());
                    if (verifiedBatch != null && verifiedBatch.asyncBinding() != null) {
                        var async = verifiedBatch.asyncBinding();
                        if (authority == null || !retention.getAsBoolean() || !authority.lockForSave(c.ownerId(), async.jobId(),
                                async.resultRevision(), async.resultDigest(), async.resultExpiresAt(), verifiedBatch.proofExpiresAt())) throw new RightsChanged();
                    }
                    var result = persistence.save(batch, ids, binding);
                    if (result.admission() == SavedPlaceCardPersistenceResult.Admission.FIRST_EXECUTION) {
                        for (var item : result.items()) if (item.actualNewInsert()) activities.record(
                            new com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.Activity(c.ownerId(),
                                com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.Kind.SAVE,
                                item.providerPlaceId(), item.cardId(), item.dbOccurredAt(), true));
                        var schedules = new ArrayList<SchedulePlaceEnrichmentUseCase.Item>();
                        for (var item : result.items()) if (item.providerPlaceId() != null) schedules.add(new SchedulePlaceEnrichmentUseCase.Item(
                                schedules.size(), item.providerPlaceId(), SchedulePlaceEnrichmentUseCase.Outcome.valueOf(item.outcome().name())));
                        if (!schedules.isEmpty()) enrichment.schedule(new SchedulePlaceEnrichmentUseCase.ScheduleCommand(
                                SchedulePlaceEnrichmentUseCase.Admission.FIRST_EXECUTION, schedules));
                    }
                    requireTime(c);
                    return result;
                });
                return saved == null ? new Failed(Reason.INTERNAL_RETRYABLE) : TransactionalSavedPlaceCardBatchUseCase.inbound(saved);
            } catch (RightsChanged revoked) { return new Failed(Reason.PROOF_INVALID); }
            catch (SavedPlaceCardPersistenceFailure failure) {
                return new Failed(switch(failure.kind()) {
                    case SOURCE_INFORMATION_STALE -> Reason.SOURCE_INFORMATION_STALE;
                    case DRAFT_CONFLICT -> Reason.DRAFT_CONFLICT;
                    case IDEMPOTENCY_CONFLICT -> Reason.IDEMPOTENCY_CONFLICT;
                    default -> Reason.INTERNAL_RETRYABLE;
                });
            } catch (RuntimeException failure) {
                if (attempt == 3 || !TransactionalSavedPlaceCardBatchUseCase.retryableSqlState(failure)) return new Failed(Reason.INTERNAL_RETRYABLE);
            }
        }
        return new Failed(Reason.INTERNAL_RETRYABLE);
    }
    private static void requireTime(Command c) {
        if (c.cancellation().getAsBoolean() || Thread.currentThread().isInterrupted() || System.nanoTime() >= c.deadlineNanos()) throw new Deadline();
    }
    private static final class RightsChanged extends RuntimeException { }
    private static final class Deadline extends RuntimeException { }
}
