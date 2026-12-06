package com.pinpop.placeidentity.bootstrap;

import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeidentity.application.service.NeutralEnrichmentInputService;
import com.pinpop.placeidentity.infrastructure.JdbcNeutralEnrichmentInputStore;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Narrow binding of the fixed service policy only. No provider configuration or credentials are read. */
public final class NeutralEnrichmentInputConfiguration {
    private NeutralEnrichmentInputConfiguration() { }
    public static class Deferred implements DeferredImportSelector {
        @Override public String[] selectImports(AnnotationMetadata metadata) { return new String[]{ApiComposition.class.getName(),WorkerComposition.class.getName()}; }
    }
    @com.pinpop.runtime.bootstrap.ApiRuntime
    @ConditionalOnBean(JdbcClient.class)
    public static class ApiComposition extends Composition {}
    @com.pinpop.runtime.bootstrap.WorkerRuntime
    @ConditionalOnBean(JdbcClient.class)
    public static class WorkerComposition extends Composition {}
    /** Shared bean factories are reachable only through an explicit API or Worker configuration. */
    public abstract static class Composition {
    @Bean @ConditionalOnMissingBean(ReadSharedPlaceInputUseCase.class)
    ReadSharedPlaceInputUseCase readSharedPlaceInputUseCase(JdbcClient jdbc,org.springframework.beans.factory.ObjectProvider<ReadSharedPlaceInputUseCase.QueryPolicy> policy) {
        return new com.pinpop.placeidentity.application.service.SharedPlaceInputService(
            new com.pinpop.placeidentity.infrastructure.JdbcSharedPlaceInputStore(jdbc),
            new ReadSharedPlaceInputUseCase.QueryPolicy(){
                public java.util.Optional<ReadSharedPlaceInputUseCase.QueryRights> pin(java.time.Instant now){var p=policy.getIfAvailable();return p==null?java.util.Optional.empty():p.pin(now);}
                public boolean current(java.util.UUID epoch,ReadSharedPlaceInputUseCase.Input input,java.time.Instant now){var p=policy.getIfAvailable();return p!=null&&p.current(epoch,input,now);}
                public boolean current(ReadSharedPlaceInputUseCase.QueryRights pin,java.time.Instant now){var p=policy.getIfAvailable();return p!=null&&p.current(pin,now);}
            },Clock.systemUTC());
    }
    @Bean @ConditionalOnMissingBean(ReadNeutralEnrichmentInputUseCase.class)
    ReadNeutralEnrichmentInputUseCase readNeutralEnrichmentInputUseCase(JdbcClient jdbc) {
        return new NeutralEnrichmentInputService(new JdbcNeutralEnrichmentInputStore(jdbc),Clock.systemUTC());
    }
    }
}
