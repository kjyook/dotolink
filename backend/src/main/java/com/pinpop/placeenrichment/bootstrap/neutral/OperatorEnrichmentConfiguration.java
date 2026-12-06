package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.placeenrichment.api.OperatorEnrichmentController;
import com.pinpop.placeenrichment.application.port.in.operator.DrainOperatorEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentAdmissionPort;
import com.pinpop.placeenrichment.application.service.operator.OperatorEnrichmentOperations;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcOperatorEnrichmentStore;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedEnrichmentStore;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.core.context.SecurityContextHolder;

final class OperatorEnrichmentConfiguration {
    static final String ENABLED="pinpop.place-enrichment-ops.enabled";
    static final String ALLOWLIST="pinpop.place-enrichment-ops.allowed-user-ids";

    static Set<UUID> allowlist(Environment environment) {
        var result=new HashSet<UUID>();
        try {
            for (String token:environment.getProperty(ALLOWLIST,"").split(",",-1)) {
                String raw=token.strip();
                UUID id=UUID.fromString(raw);
                if (!id.toString().equals(raw) || !result.add(id)) return Set.of();
            }
            return Set.copyOf(result);
        } catch (IllegalArgumentException malformed) {
            return Set.of();
        }
    }

    @ApiRuntime
    @ConditionalOnProperty(name={ENABLED,"pinpop.auth.enabled","pinpop.auth.serving-enabled"},havingValue="true")
    @Import(OperatorEnrichmentController.class)
    static class Api {
        @Bean OperatorEnrichmentController.Actor operatorEnrichmentActor() {
            return ()->{
                var auth=SecurityContextHolder.getContext().getAuthentication();
                return auth!=null&&auth.isAuthenticated()&&auth.getPrincipal() instanceof RequestPrincipal principal
                        ?principal.userId():null;
            };
        }

        @Bean OperatorEnrichmentUseCase operatorEnrichmentOperations(JdbcClient jdbc,JdbcTransactionManager transactions,
                JdbcSharedEnrichmentStore shared,SharedEnrichmentConfiguration config,ReadSharedPlaceInputUseCase inputs,
                NeutralEnrichmentAdmissionPort quota,OperatorAuthority authority,Environment environment,
                com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState policies) {
            var boundary=new OperatorEnrichmentTransactions(jdbc,transactions);
            return new OperatorEnrichmentOperations(new JdbcOperatorEnrichmentStore(jdbc,shared,boundary::checkBudget),
                    boundary,shared,config,inputs,quota,authority,allowlist(environment),
                    ()->environment.getProperty(ENABLED,Boolean.class,false),OperatorEnrichmentController::pageBytes,policies);
        }
    }

    @WorkerRuntime
    @ConditionalOnProperty(name=ENABLED,havingValue="true")
    static class Worker {
        @Bean(destroyMethod="close") Drain operatorEnrichmentDrain(JdbcClient jdbc,JdbcTransactionManager transactions,
                JdbcSharedEnrichmentStore shared,SharedEnrichmentConfiguration config,ReadSharedPlaceInputUseCase inputs,
                NeutralEnrichmentAdmissionPort quota,OperatorAuthority authority,Environment environment,
                org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries) {
            var actors=allowlist(environment);
            var boundary=new OperatorEnrichmentTransactions(jdbc,transactions);
            var store=new JdbcOperatorEnrichmentStore(jdbc,shared,boundary::checkBudget);
            var operations=new OperatorEnrichmentOperations(store,boundary,shared,config,inputs,quota,authority,actors,
                ()->environment.getProperty(ENABLED,Boolean.class,false),ignored->{throw new IllegalStateException("operator inventory is API only");});
            var registry=registries.getIfAvailable();
            if(registry==null)return new Drain(operations);
            var metrics=new OperatorQueueObservation(registry,()->boundary.transact(System.nanoTime()+150_000_000L,true,()->{
                if(!store.ready())return null;
                var now=store.clock();
                var profiles=config.profiles();
                boolean ready=config.deferredAdmissionEnabled()&&!config.readPolicyMismatch()&&shared.maintenanceHealthy()
                    &&config.budget().filter(budget->now.isBefore(budget.validUntil())).isPresent()
                    &&profiles.stream().anyMatch(profile->profile.permitsPlaceEnrichment(false,now));
                boolean photos=ready&&shared.photoWorkerReady()
                    &&profiles.stream().anyMatch(profile->profile.permitsPlaceEnrichment(true,now));
                return store.backlog(actors, ready, photos,
                        (epoch, place) -> operations.hasCurrentQueueInput(epoch, place, now));
            }));
            return new Drain(()->{
                int drained=operations.drain();
                metrics.refresh();
                return drained;
            });
        }
    }

    static final class Drain implements AutoCloseable {
        private final ScheduledExecutorService executor=Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("operator-enrichment-drain").factory());
        Drain(DrainOperatorEnrichmentUseCase operations) {
            executor.scheduleWithFixedDelay(operations::drain,5,5,TimeUnit.SECONDS);
        }
        @Override public void close() { executor.shutdownNow(); }
    }
}
