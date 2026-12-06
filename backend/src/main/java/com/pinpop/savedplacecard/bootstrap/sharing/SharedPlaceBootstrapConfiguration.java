package com.pinpop.savedplacecard.bootstrap.sharing;

import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase;
import com.pinpop.placeresolution.application.port.in.NaverCandidateAuthorityUseCase;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import com.pinpop.savedplacecard.application.service.neutral.SharedPlaceService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcSharedPlaceStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * Community sharing adapter over the neutral save path. Exists only with the community flag; without shared enrichment or
 * the image reader every place simply has no photo.
 */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "pinpop.community.enabled", havingValue = "true")
@Import(SharedPlaceBootstrapConfiguration.DeferredComposition.class)
public class SharedPlaceBootstrapConfiguration {
    static class DeferredComposition implements DeferredImportSelector {
        @Override public String[] selectImports(AnnotationMetadata metadata) { return new String[] { Composition.class.getName() }; }
    }

    @ApiRuntime
    @ConditionalOnBean({ JdbcClient.class, JdbcTransactionManager.class, NeutralPlaceAccessUseCase.class, NaverCandidateAuthorityUseCase.class })
    static class Composition {
        @Bean SharedPlaceUseCase sharedPlaceUseCase(JdbcClient jdbc, JdbcTransactionManager manager, NeutralPlaceAccessUseCase access,
                NaverCandidateAuthorityUseCase identities, ObjectProvider<RecordMyHomeActivityUseCase> activities,
                ObjectProvider<ScheduleNeutralEnrichmentUseCase> enrichment, ObjectProvider<ReadSharedEnrichmentUseCase> photos,
                ObjectProvider<ReadSharedImageObjectUseCase> objects, Environment environment) {
            return new SharedPlaceService(new TransactionTemplateNeutralPlaceTransactions(manager), new JdbcNeutralPlacePersistenceStore(jdbc),
                new JdbcSharedPlaceStore(jdbc), access, identities,
                RecordMyHomeActivityUseCase.deferred(() -> activities.getIfAvailable(RecordMyHomeActivityUseCase::disabled)),
                enrichment.getIfAvailable(ScheduleNeutralEnrichmentUseCase::disabled), photos.getIfAvailable(() -> NO_PHOTOS),
                objects.getIfAvailable(() -> NO_OBJECTS), () -> environment.getProperty("pinpop.saved-place-card.enabled", Boolean.class, false));
        }
    }

    private static final ReadSharedEnrichmentUseCase NO_PHOTOS = (UUID epoch, List<UUID> ids) -> new ReadSharedEnrichmentUseCase.Batch(Instant.EPOCH, Map.of());
    private static final ReadSharedImageObjectUseCase NO_OBJECTS = new ReadSharedImageObjectUseCase() {
        @Override public boolean ready() { return false; }
        @Override public byte[] read(UUID imageId, String version, Duration remaining) { throw new IllegalStateException("shared image reader unavailable"); }
    };
}
