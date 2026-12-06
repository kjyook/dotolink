package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase;
import com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase;
import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;

/** Public proof validation remains in the shared batch core; the Worker does not expose this adapter. */
public final class SaveNaverPlaceBatchService implements SaveNaverPlaceBatchUseCase {
    private final NeutralPlaceBatchCore core;
    public SaveNaverPlaceBatchService(NeutralPlaceTransactions tx,NeutralPlacePersistenceStore store,NaverSelectionProofUseCase proofs,
            NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,ReadNaverExtractionSourceUseCase sources,
            NaverDurableSourceUseCase durable,CheckExtractionSelectionAuthorityUseCase authority,RecordMyHomeActivityUseCase activities,
            java.util.function.BooleanSupplier writes) {
        this(tx,store,proofs,access,identities,sources,durable,authority,activities,writes,ScheduleNeutralEnrichmentUseCase.disabled());
    }
    public SaveNaverPlaceBatchService(NeutralPlaceTransactions tx,NeutralPlacePersistenceStore store,NaverSelectionProofUseCase proofs,
            NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,ReadNaverExtractionSourceUseCase sources,
            NaverDurableSourceUseCase durable,CheckExtractionSelectionAuthorityUseCase authority,RecordMyHomeActivityUseCase activities,
            java.util.function.BooleanSupplier writes,ScheduleNeutralEnrichmentUseCase enrichment) {
        core=new NeutralPlaceBatchCore(tx,store,proofs,access,identities,sources,durable,authority,activities,writes,enrichment);
    }
    public SaveNaverPlaceBatchService withRecommendation(com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation value){core.withRecommendation(value);return this;}
    public SaveNaverPlaceBatchService withEnrichmentIntents(java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase> value){core.withEnrichmentIntents(value);return this;}
    public SaveNaverPlaceBatchService withSharedEnrichment(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase value){core.withSharedEnrichment(value);return this;}
    @Override public Compared compare(Comparison command){return core.compare(command);}
    @Override public Saved save(Command command){return core.save(command);}
}
