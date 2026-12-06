package com.pinpop.savedplacecard.bootstrap.persistence;

import java.util.function.BooleanSupplier;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.SourceInformationRepository;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;
import com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads a consistent private snapshot. Comparison never reserves, acquires or persists provider data. */
public final class TransactionalSourceInformationComparisonUseCase implements CompareSourceInformationUseCase {
    private static final Logger LOGGER = LoggerFactory.getLogger(TransactionalSourceInformationComparisonUseCase.class);
    private final SavedPlaceCardVerificationService verification;
    private final SourceInformationRepository repository;
    private final TransactionTemplate transactions;
    private final BooleanSupplier enabled, retention;
    private final CheckExtractionSelectionAuthorityUseCase authority;
    public TransactionalSourceInformationComparisonUseCase(SavedPlaceCardVerificationService verification,
            SourceInformationRepository repository, TransactionTemplate transactions, BooleanSupplier enabled,
            BooleanSupplier retention, CheckExtractionSelectionAuthorityUseCase authority) {
        this.verification=verification; this.repository=repository; this.transactions=transactions;
        this.enabled=enabled; this.retention=retention; this.authority=authority;
    }
    @Override public Result compare(Command c) {
        String stage = "SOURCE";
        try {
            try { new SavedPlaceCardBatch.Source(c.url(), "INSTAGRAM", "UNKNOWN", null); }
            catch (IllegalArgumentException invalid) { return new Failed(SavePlaceCardBatchResult.Reason.REQUEST_INVALID); }
            stage = "READINESS";
            if (!enabled.getAsBoolean()) {
                LOGGER.warn("source_information_comparison_service outcome=REJECTED stage=READINESS reason=NOT_READY");
                return new Failed(SavePlaceCardBatchResult.Reason.UNAVAILABLE);
            }
            requireTime(c);
            stage = "PROOF";
            var result = verification.verify(new SavePlaceCardBatchCommand(c.ownerId(), c.saveProof(), c.selectedCandidateIds(),
                    "00000000-0000-4000-8000-000000000210"), true);
            if (result instanceof SavedPlaceCardVerificationService.Verification.Rejected rejected) {
                LOGGER.warn("source_information_comparison_service outcome=REJECTED stage=PROOF reason={}", rejected.reason());
                return new Failed(rejected.reason());
            }
            var verified = (SavedPlaceCardVerificationService.Verification.Verified) result;
            if (!verified.batch().source().normalizedUrl().equals(c.url())) return new Failed(SavePlaceCardBatchResult.Reason.PROOF_INVALID);
            stage = "RETENTION";
            if (verified.ownerBoundV3() && !retention.getAsBoolean()) return new Failed(SavePlaceCardBatchResult.Reason.UNAVAILABLE);
            var async = verified.asyncBinding();
            if (async != null) {
                stage = "AUTHORITY";
                if (authority == null) {
                    LOGGER.warn("source_information_comparison_service outcome=REJECTED stage=AUTHORITY reason=NOT_AVAILABLE");
                    return new Failed(SavePlaceCardBatchResult.Reason.UNAVAILABLE);
                }
                if (!authority.permits(c.ownerId(), async.jobId(), async.resultRevision(), async.resultDigest(), async.resultExpiresAt(),
                        Math.max(1, (c.deadlineNanos() - System.nanoTime()) / 1_000_000L))) return new Failed(SavePlaceCardBatchResult.Reason.PROOF_INVALID);
            }
            requireTime(c);
            stage = "REPOSITORY";
            var read = new TransactionTemplate(transactions.getTransactionManager(), transactions);
            read.setReadOnly(true);
            read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            read.setTimeout(Math.max(1, (int) Math.ceil((c.deadlineNanos() - System.nanoTime()) / 1_000_000_000.0)));
            var compared = read.execute(status -> repository.compare(verified.batch(), false));
            requireTime(c);
            if (compared == null || compared.size() != c.selectedCandidateIds().size()) throw new IllegalStateException("comparison count");
            return new Compared(compared.stream().map(item -> new Item(c.selectedCandidateIds().get(item.ordinal()),
                    item.cardId(), item.revision(), item.action(), item.existingInformation(), item.incomingInformation())).toList());
        } catch (RuntimeException unavailable) {
            LOGGER.warn("source_information_comparison_service outcome=REJECTED stage={} failure={}", stage, unavailable.getClass().getSimpleName());
            return new Failed(SavePlaceCardBatchResult.Reason.UNAVAILABLE);
        }
    }
    private static void requireTime(Command c) {
        if (c.cancelled().getAsBoolean() || Thread.currentThread().isInterrupted() || System.nanoTime() >= c.deadlineNanos())
            throw new IllegalStateException("comparison deadline");
    }
}
