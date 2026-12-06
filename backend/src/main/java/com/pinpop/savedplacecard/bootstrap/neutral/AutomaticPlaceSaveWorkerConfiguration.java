package com.pinpop.savedplacecard.bootstrap.neutral;

import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.savedplacecard.application.port.in.AutomaticallySaveNaverPlacesUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** No public save, proof, MVC, search or library reader beans. */
@WorkerRuntime
@ConditionalOnProperty(name={"pinpop.extraction-jobs.enabled","pinpop.placeresolution.naver.enabled","pinpop.saved-place-card.enabled"},havingValue="true")
public class AutomaticPlaceSaveWorkerConfiguration {
    @Bean AutomaticallySaveNaverPlacesUseCase automaticallySaveNaverPlaces(JdbcClient jdbc,NeutralPlaceAccessUseCase access,
            NaverCandidateAuthorityUseCase identities,ReadNaverExtractionSourceUseCase sources,NaverDurableSourceUseCase durable,
            CheckExtractionSelectionAuthorityUseCase authority,ObjectProvider<RecordMyHomeActivityUseCase> activity,
            ObjectProvider<EnrichmentIntentUseCase> intents, org.springframework.core.env.Environment environment) {
        // The completion adapter already owns a nested savepoint. Opening REQUIRED here would mark
        // the outer Job transaction rollback-only on a recoverable manual-selection decision.
        var tx=new NeutralPlaceTransactions(){
            public <T>T write(long deadline,java.util.function.Supplier<T> action){
                if(!TransactionSynchronizationManager.isActualTransactionActive()||deadline-System.nanoTime()<=0)
                    throw new IllegalStateException("live completion transaction required");
                T result=action.get();if(deadline-System.nanoTime()<=0)throw new IllegalStateException("completion deadline");return result;
            }
            public <T>T read(long deadline,java.util.function.Supplier<T> action){return write(deadline,action);}
        };
        var core=new NeutralPlaceBatchCore(tx,new JdbcNeutralPlacePersistenceStore(jdbc),null,access,identities,sources,durable,authority,
            RecordMyHomeActivityUseCase.deferred(()->activity.getIfAvailable(RecordMyHomeActivityUseCase::disabled)),
            ()->environment.getProperty("pinpop.saved-place-card.enabled",Boolean.class,false))
            .withEnrichmentIntents(intents::getIfAvailable)
            .withAutomaticEnrichment(() -> environment.getProperty("pinpop.shared-place-enrichment.enabled", Boolean.class, false)
                    && environment.getProperty("pinpop.saved-place-card.enrichment-intents.drainer-enabled", Boolean.class, false));
        return new AutomaticallySaveNaverPlacesService(core);
    }
}
