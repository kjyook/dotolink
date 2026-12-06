package com.pinpop.placeresolution.bootstrap;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.placeresolution.api.bookmarkimport.NaverBookmarkImportController;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.service.bookmarkimport.NaverBookmarkImportService;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.infrastructure.bookmarkimport.*;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

@ApiRuntime
@Import(NaverBookmarkImportController.class)
public class NaverBookmarkImportBootstrapConfiguration {
    /** Enrichment-only Workers need current rights, without constructing search/provider clients. */
    @com.pinpop.runtime.bootstrap.WorkerRuntime
    @Conditional(NeedsWorkerAuthority.class)
    public static class WorkerAuthority {
        @Bean NeutralPlaceAccessUseCase bookmarkWorkerPlaceAccess(org.springframework.jdbc.support.JdbcTransactionManager manager,Environment environment){
            var store=new com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore(
                    new org.springframework.jdbc.core.JdbcTemplate(java.util.Objects.requireNonNull(manager.getDataSource())));
            return new com.pinpop.placeresolution.application.service.NeutralPlaceAccessService(store,
                    ()->environment.getProperty("pinpop.placeresolution.naver.enabled",Boolean.class,false),Clock.systemUTC())
                    .withBookmarkRights(revision -> new JdbcNaverBookmarkRights(
                            () -> JdbcClient.create(java.util.Objects.requireNonNull(manager.getDataSource())),
                            environment.getProperty("pinpop.naver-bookmark-import.policy-revision", ""))
                            .state(revision).readable());
        }
    }
    public static class NeedsWorkerAuthority implements Condition {
        public boolean matches(ConditionContext context,org.springframework.core.type.AnnotatedTypeMetadata metadata){
            var e=context.getEnvironment();
            return e.getProperty("pinpop.saved-place-card.enrichment-intents.drainer-enabled",Boolean.class,false)
                    &&!(e.getProperty("pinpop.extraction-jobs.enabled",Boolean.class,false)
                    &&e.getProperty("pinpop.extraction-jobs.worker-enabled",Boolean.class,false));
        }
    }
    @Bean NaverBookmarkImportProperties naverBookmarkImportProperties(Environment environment) {
        String flag = environment.getProperty("pinpop.naver-bookmark-import.enabled", "false");
        if (!flag.equals("true") && !flag.equals("false")) throw new IllegalArgumentException("invalid bookmark import flag");
        return new NaverBookmarkImportProperties(Boolean.parseBoolean(flag), environment.getProperty("pinpop.naver-bookmark-import.policy-revision", ""));
    }
    @Bean JdbcNaverBookmarkRights naverBookmarkRights(ObjectProvider<JdbcClient> jdbc, NaverBookmarkImportProperties properties) {
        return new JdbcNaverBookmarkRights(jdbc::getIfAvailable, properties.policyRevision());
    }
    @Bean(destroyMethod = "shutdownNow") ExecutorService naverBookmarkHttpExecutor() {
        return Executors.newFixedThreadPool(2, Thread.ofPlatform().name("naver-bookmark-http-", 0).factory());
    }
    @Bean NaverBookmarkImportTokenService naverBookmarkImportTokens(PlaceResolutionProperties properties, NaverBookmarkImportProperties imports, JdbcNaverBookmarkRights rights) {
        var keys = properties.getSaveProof();
        return new NaverBookmarkImportTokenService(PlaceSaveProofKeyring.parse(keys.getKeys(), keys.getActiveKid()),
                Clock.systemUTC(), new SecureRandom(), imports.policyRevision()).withLocalRights(rights);
    }
    @Bean NaverBookmarkImportUseCase naverBookmarkImportUseCase(NaverBookmarkImportProperties properties,
            NaverBookmarkImportTokenService tokens, NeutralPlaceAccessUseCase access, NaverMapPlaceSearchUseCase searches,
            NaverSelectionProofUseCase proofs, JdbcNaverBookmarkRights rights, @Qualifier("naverBookmarkHttpExecutor") ExecutorService executor,
            org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries) {
        return new NaverBookmarkImportService(properties::enabled, properties.policyRevision(),
                new NaverBookmarkAcquisition(new BookmarkHttpTransport(executor)), tokens, access, searches, proofs,
                Clock.systemUTC(), System::nanoTime, Thread::sleep, new BookmarkImportMetrics(registries.getIfAvailable()), rights, true);
    }
}
