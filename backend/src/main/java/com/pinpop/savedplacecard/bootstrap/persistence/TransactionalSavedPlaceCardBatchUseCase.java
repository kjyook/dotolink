package com.pinpop.savedplacecard.bootstrap.persistence;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.Admission;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.ScheduleCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Failed;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Reason;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistencePort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardCommittedReplayPort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService.Verification;
import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds.SelectionIds;

import org.springframework.transaction.support.TransactionTemplate;

/** Verifies outside JDBC, then owns the one transaction and its narrow retry loop. */
public final class TransactionalSavedPlaceCardBatchUseCase
		implements SavePlaceCardBatchUseCase, com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase {

	private static final int MAXIMUM_ATTEMPTS = 3;
    private com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase mapProofs;
    private BooleanSupplier legacyProviderWrites=()->true;
    public TransactionalSavedPlaceCardBatchUseCase withLegacyProviderWrites(BooleanSupplier allowed){this.legacyProviderWrites=Objects.requireNonNull(allowed);return this;}
    private boolean permitsLegacyProviderWrite(){try{return legacyProviderWrites.getAsBoolean();}catch(RuntimeException unavailable){return false;}}
    private BooleanSupplier mapWrites=()->false;
    private BooleanSupplier mapReads=()->false;
    public TransactionalSavedPlaceCardBatchUseCase withMapSupport(com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase proofs,
            BooleanSupplier reads,BooleanSupplier writes){this.mapProofs=proofs;this.mapReads=reads;this.mapWrites=writes;return this;}
    private com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase activities = com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled();
    private java.util.function.Consumer<UUID> prepareSourceOwner = ignored -> {};
    public TransactionalSavedPlaceCardBatchUseCase withMyHomeActivities(com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase activities,
            java.util.function.Consumer<UUID> prepareSourceOwner) {
        this.activities = Objects.requireNonNull(activities); this.prepareSourceOwner = Objects.requireNonNull(prepareSourceOwner); return this;
    }
    private com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase selectionAuthority;
    public TransactionalSavedPlaceCardBatchUseCase withSelectionAuthority(com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase authority) { this.selectionAuthority=authority; return this; }
    private static final class RightsChanged extends RuntimeException { }


	private final SavedPlaceCardVerificationService verification;

	private final SavedPlaceCardPersistencePort persistence;

	private final TransactionTemplate transactions;

	private final SchedulePlaceEnrichmentUseCase enrichmentScheduling;
	private final SavedPlaceCardCommittedReplayPort committedReplay;
	private final SavedPlaceCardV3ReplayVerifierPort replayVerifier;
	private final BooleanSupplier retentionAuthorized;

	public TransactionalSavedPlaceCardBatchUseCase(
			SavedPlaceCardVerificationService verification,
			SavedPlaceCardPersistencePort persistence,
			TransactionTemplate transactions) {
		this(verification, persistence, transactions, ignored ->
				SchedulePlaceEnrichmentUseCase.ScheduleResult.none());
	}

	public TransactionalSavedPlaceCardBatchUseCase(
			SavedPlaceCardVerificationService verification,
			SavedPlaceCardPersistencePort persistence,
			TransactionTemplate transactions,
			SchedulePlaceEnrichmentUseCase enrichmentScheduling) {
		this.verification = Objects.requireNonNull(verification, "verification");
		this.persistence = Objects.requireNonNull(persistence, "persistence");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.enrichmentScheduling = Objects.requireNonNull(
				enrichmentScheduling, "enrichmentScheduling");
		this.committedReplay = (owner, digest, count) ->
				new SavedPlaceCardCommittedReplayPort.Missing();
		this.replayVerifier = unavailableReplayVerifier();
		this.retentionAuthorized = () -> true;
	}

	public TransactionalSavedPlaceCardBatchUseCase(
			SavedPlaceCardVerificationService verification,
			SavedPlaceCardPersistencePort persistence,
			TransactionTemplate transactions,
			SchedulePlaceEnrichmentUseCase enrichmentScheduling,
			SavedPlaceCardCommittedReplayPort committedReplay,
			SavedPlaceCardV3ReplayVerifierPort replayVerifier,
			BooleanSupplier retentionAuthorized) {
		this.verification = Objects.requireNonNull(verification, "verification");
		this.persistence = Objects.requireNonNull(persistence, "persistence");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.enrichmentScheduling = Objects.requireNonNull(
				enrichmentScheduling, "enrichmentScheduling");
		this.committedReplay = Objects.requireNonNull(committedReplay, "committedReplay");
		this.replayVerifier = Objects.requireNonNull(replayVerifier, "replayVerifier");
		this.retentionAuthorized = Objects.requireNonNull(
				retentionAuthorized, "retentionAuthorized");
	}

	@Override
	public SavePlaceCardBatchResult save(SavePlaceCardBatchCommand command) {
		if (!this.verification.validRequest(command)) {
			return new SavePlaceCardBatchResult.Failed(Reason.REQUEST_INVALID);
		}
		byte[] idempotencyDigest = com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests
				.idempotency(command.idempotencyKey());
		SavedPlaceCardCommittedReplayPort.Lookup lookup;
		try {
			lookup = this.committedReplay.find(command.ownerId(), idempotencyDigest,
					command.selectedCandidateIds().size());
		}
		catch (RuntimeException failure) {
			return new SavePlaceCardBatchResult.Failed(Reason.INTERNAL_RETRYABLE);
		}
		if (lookup instanceof SavedPlaceCardCommittedReplayPort.V3 replay) {
			if (!this.replayVerifier.matches(
					replay.keyId(), replay.verifier(), replayInput(command))) {
				return new SavePlaceCardBatchResult.Failed(Reason.IDEMPOTENCY_CONFLICT);
			}
			if (!replay.complete() || replay.result() == null) {
				return new SavePlaceCardBatchResult.Failed(Reason.INTERNAL_RETRYABLE);
			}
			return inbound(replay.result());
		}
		Verification decision = this.verification.verify(command);
		if (decision instanceof Verification.Rejected rejected) {
			return new SavePlaceCardBatchResult.Failed(rejected.reason());
		}
		Verification.Verified verified = (Verification.Verified) decision;
		if (verified.ownerBoundV3() && !this.retentionAuthorized.getAsBoolean()) {
			return new SavePlaceCardBatchResult.Failed(Reason.UNAVAILABLE);
		}
		SavedPlaceCardBatch batch = verified.batch();
        boolean hasKakao=batch.selections().stream().anyMatch(item->"KAKAO".equals(item.provider()));
        if(hasKakao&&!permitsLegacyProviderWrite())return new SavePlaceCardBatchResult.Failed(Reason.PROOF_INVALID);
		SavedPlaceCardV3ReplayVerifierPort.Binding replayBinding =
				verified.proofVersion() >= 3 ? this.replayVerifier.bind(new SavedPlaceCardV3ReplayVerifierPort.Input(
                        command.ownerId(), command.idempotencyKey(), command.saveProof(),
                        command.selectedCandidateIds(), verified.proofVersion())) : null;
		SavedPlaceCardPersistenceIds ids = identifiers(batch);
		for (int attempt = 1; attempt <= MAXIMUM_ATTEMPTS; attempt++) {
			try {
				SavedPlaceCardPersistenceResult result = this.transactions.execute(status -> {
                    if(hasKakao&&!permitsLegacyProviderWrite())throw new RightsChanged();
                    activities.prepareOwner(command.ownerId());
                    prepareSourceOwner.accept(command.ownerId());
					if (verified.asyncBinding() != null) {
                        var binding = verified.asyncBinding();
                        if (selectionAuthority == null || !retentionAuthorized.getAsBoolean() || !selectionAuthority.lockForSave(command.ownerId(), binding.jobId(), binding.resultRevision(), binding.resultDigest(), binding.resultExpiresAt(), verified.proofExpiresAt())) throw new RightsChanged();
                    }
                    return commitPrepared(batch,ids,replayBinding);
				});
				return result == null ? new SavePlaceCardBatchResult.Failed(Reason.INTERNAL_RETRYABLE) : inbound(result);
			}
			catch (RightsChanged revoked) { return new SavePlaceCardBatchResult.Failed(Reason.PROOF_INVALID); }
            catch (SavedPlaceCardPersistenceFailure failure) {
				return new SavePlaceCardBatchResult.Failed(switch (failure.kind()) {
					case DRAFT_CONFLICT -> Reason.DRAFT_CONFLICT;
                    case IDEMPOTENCY_CONFLICT -> Reason.IDEMPOTENCY_CONFLICT;
					case SOURCE_INFORMATION_STALE, OWNER_MISSING, REVISION_LIMIT, INVARIANT -> Reason.INTERNAL_RETRYABLE;
				});
			}
			catch (RuntimeException failure) {
				if (!retryableSqlState(failure) || attempt == MAXIMUM_ATTEMPTS) {
					return new SavePlaceCardBatchResult.Failed(Reason.INTERNAL_RETRYABLE);
				}
			}
		}
		return new SavePlaceCardBatchResult.Failed(Reason.INTERNAL_RETRYABLE);
	}

    private SavedPlaceCardPersistenceResult commitPrepared(SavedPlaceCardBatch batch,SavedPlaceCardPersistenceIds ids,
            SavedPlaceCardV3ReplayVerifierPort.Binding replayBinding) {
        SavedPlaceCardPersistenceResult saved = this.persistence.save(
							batch, ids, replayBinding);
					if (saved.admission()
							== SavedPlaceCardPersistenceResult.Admission.FIRST_EXECUTION) {
						this.enrichmentScheduling.schedule(schedulingCommand(saved));
                        for (var item : saved.items()) if (item.actualNewInsert()) activities.record(
                            new com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.Activity(batch.ownerId(),
                                com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.Kind.SAVE,
                                item.providerPlaceId(), item.cardId(), item.dbOccurredAt(), true));
					}
					return saved;
    }
    @Override public com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Result saveMap(
            com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Command command) {
        byte[] fingerprint;byte[] key;
        try {
            if(command.ownerId()==null||command.idempotencyKey()==null||!command.idempotencyKey().matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))
                return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_REQUEST_INVALID);
            fingerprint=com.pinpop.savedplacecard.domain.MapPlaceVisitDigests.mapSave(command.ownerId(),command.resultId(),command.selectionProof());
            key=com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests.idempotency(command.idempotencyKey());
        }catch(RuntimeException invalid){return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_REQUEST_INVALID);}
        if(!mapReads.getAsBoolean())return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_UNAVAILABLE);
        try {
            var replay=committedReplay.findMap(command.ownerId(),key);
            if(replay!=null) {
                if(!java.security.MessageDigest.isEqual(fingerprint,replay.fingerprint()))return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_IDEMPOTENCY_CONFLICT);
                if(!replay.complete()||replay.result()==null)return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_INTERNAL_ERROR);
                return mapResult(replay.result());
            }
        }catch(RuntimeException failed){return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_UNAVAILABLE);}
        if(!permitsLegacyProviderWrite())return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_PROOF_INVALID);
        if(!mapWrites.getAsBoolean()||mapProofs==null)return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_UNAVAILABLE);
        var verified=mapProofs.verify(command.ownerId(),command.selectionProof(),command.resultId());
        if(verified instanceof com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase.Rejected rejection)
            return mapFailed(switch(rejection.reason()){
                case INVALID->com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_PROOF_INVALID;
                case EXPIRED->com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_PROOF_EXPIRED;
                case UNAVAILABLE->com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_UNAVAILABLE;
            });
        SavedPlaceCardBatch batch;
        try{batch=mapBatch(command,(com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase.Selection)verified,key,fingerprint);}
        catch(RuntimeException invalid){return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_PROOF_INVALID);}
        var ids=identifiers(batch);
        for(int attempt=1;attempt<=MAXIMUM_ATTEMPTS;attempt++)try{
            var saved=transactions.execute(status->{
                if(!permitsLegacyProviderWrite())throw new RightsChanged();
                if(!mapWrites.getAsBoolean())throw new MapUnavailable();
                activities.prepareOwner(command.ownerId());prepareSourceOwner.accept(command.ownerId());
                return commitPrepared(batch,ids,null);
            });
            return saved==null?mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_INTERNAL_ERROR):mapResult(saved);
        }catch(RightsChanged revoked){return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_PROOF_INVALID);}
        catch(MapUnavailable disabled){return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_UNAVAILABLE);}
        catch(SavedPlaceCardPersistenceFailure failed){return mapFailed(failed.kind()==SavedPlaceCardPersistenceFailure.Kind.IDEMPOTENCY_CONFLICT
            ?com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_IDEMPOTENCY_CONFLICT:com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_INTERNAL_ERROR);}
        catch(RuntimeException failed){if(!retryableSqlState(failed)||attempt==MAXIMUM_ATTEMPTS)return mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code.MAP_SAVE_INTERNAL_ERROR);}
        throw new IllegalStateException("bounded map save attempts exhausted");
    }
    private static SavedPlaceCardBatch mapBatch(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Command command,
            com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase.Selection selected,byte[] key,byte[] fingerprint){
        var at=java.time.Instant.ofEpochSecond(selected.observedAt());
        var provisional=new SavedPlaceCardBatch.Selection(0,"KAKAO",selected.providerPlaceId(),at,selected.observedAt(),1,
            selected.placeName(),selected.categoryName(),selected.categoryGroupCode(),selected.categoryGroupName(),selected.phone(),selected.addressName(),selected.roadAddressName(),
            selected.longitude().setScale(15,java.math.RoundingMode.UNNECESSARY),selected.latitude().setScale(15,java.math.RoundingMode.UNNECESSARY),selected.placeUrl(),null,new byte[32],null,"MANUAL_USER_SELECTED",null);
        var selection=new SavedPlaceCardBatch.Selection(0,provisional.provider(),provisional.providerPlaceId(),at,selected.observedAt(),1,
            provisional.placeName(),provisional.categoryName(),provisional.categoryGroupCode(),provisional.categoryGroupName(),provisional.phone(),provisional.addressName(),provisional.roadAddressName(),
            provisional.longitude(),provisional.latitude(),provisional.placeUrl(),null,com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests.observation(provisional),null,"MANUAL_USER_SELECTED",null);
        byte[] proofDigest;
        try{proofDigest=java.security.MessageDigest.getInstance("SHA-256").digest(command.selectionProof().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        return new SavedPlaceCardBatch(command.ownerId(),new SavedPlaceCardBatch.Source(selected.placeUrl(),"KAKAO_MAP","PLACE",null),List.of(selection),key,fingerprint,null,false,java.util.Map.of(),
            new SavedPlaceCardBatch.MapAuthority(command.resultId(),proofDigest));
    }
    private static com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Saved mapResult(SavedPlaceCardPersistenceResult saved){
        if(saved.items().size()!=1)throw new IllegalStateException("map save result invariant failed");
        var item=saved.items().getFirst();return new com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Saved(item.cardId(),SavePlaceCardBatchResult.Outcome.valueOf(item.outcome().name()));
    }
    private static com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Failed mapFailed(com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code code){return new com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Failed(code);}
    private static final class MapUnavailable extends RuntimeException { }

	private static SavedPlaceCardV3ReplayVerifierPort unavailableReplayVerifier() {
		return new SavedPlaceCardV3ReplayVerifierPort() {
			@Override
			public Binding bind(Input input) {
				throw new IllegalStateException("v3 replay verifier is unavailable");
			}

			@Override
			public boolean matches(String keyId, byte[] expected,
					Input input) {
				return false;
			}
		};
	}

	private static SavedPlaceCardV3ReplayVerifierPort.Input replayInput(
			SavePlaceCardBatchCommand command) {
		return new SavedPlaceCardV3ReplayVerifierPort.Input(
				command.ownerId(), command.idempotencyKey(), command.saveProof(),
				command.selectedCandidateIds());
	}

	private static ScheduleCommand schedulingCommand(
			SavedPlaceCardPersistenceResult result) {
		return new ScheduleCommand(
				Admission.valueOf(result.admission().name()),
				result.items().stream()
						.map(item -> new SchedulePlaceEnrichmentUseCase.Item(
								item.selectionIndex(), item.providerPlaceId(),
								SchedulePlaceEnrichmentUseCase.Outcome.valueOf(
										item.outcome().name())))
						.toList());
	}

	static SavePlaceCardBatchResult inbound(
			SavedPlaceCardPersistenceResult result) {
		return new SavePlaceCardBatchResult.Saved(result.items().stream()
				.map(item -> new SavePlaceCardBatchResult.Item(
						item.selectionIndex(), item.cardId(),
						SavePlaceCardBatchResult.Outcome.valueOf(item.outcome().name()),
						item.revision()))
				.toList());
	}

	static SavedPlaceCardPersistenceIds identifiers(SavedPlaceCardBatch batch) {
		List<SelectionIds> selections = new ArrayList<>();
		for (SavedPlaceCardBatch.Selection selection : batch.selections()) {
			selections.add(new SelectionIds(
					selection.ordinal(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()));
		}
		return new SavedPlaceCardPersistenceIds(
				UUID.randomUUID(), UUID.randomUUID(), selections);
	}

	static boolean retryableSqlState(Throwable failure) {
		Throwable current = failure;
		while (current != null) {
			if (current instanceof SQLException sqlException) {
				String state = sqlException.getSQLState();
				if ("40001".equals(state) || "40P01".equals(state)) {
					return true;
				}
			}
			current = current.getCause();
		}
		return false;
	}
}
