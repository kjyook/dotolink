package com.pinpop.placeenrichment.bootstrap.outbox;

import com.pinpop.auth.application.port.in.readiness.AuthRoutinePrivilegeReadiness;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation;
import com.pinpop.placeenrichment.application.service.scheduling.PlaceEnrichmentSchedulingService;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;
import com.pinpop.runtime.bootstrap.ApiRuntime;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.core.env.Environment;

/** API-only, default-off composition for atomic saved-card enrichment scheduling. */
@ApiRuntime
@ConditionalOnProperty(
		name = "pinpop.place-enrichment.scheduling-enabled", havingValue = "true")
public class PlaceEnrichmentSchedulingBootstrapConfiguration {

	@Bean
	PlaceEnrichmentRuntimeReadiness apiPlaceEnrichmentRuntimeReadiness(
			JdbcClient jdbcClient,
			AuthRoutinePrivilegeReadiness routinePrivileges, Environment environment) {
		PlaceEnrichmentRuntimeReadiness readiness =
				new PlaceEnrichmentRuntimeReadiness(jdbcClient, routinePrivileges);
		if (!readiness.isReady() || environment.getProperty("pinpop.place-enrichment.map-first-admission-enabled", Boolean.class, false)
				&& !readiness.mapFirstReady()) {
			throw new IllegalStateException("place enrichment V6 runtime is not ready");
		}
		return readiness;
	}

	@Bean
	PlaceEnrichmentSchedulingPersistencePort placeEnrichmentSchedulingPersistencePort(
			JdbcClient jdbcClient, org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext> traceContexts) {
		return new JdbcPlaceEnrichmentPersistenceAdapter(jdbcClient, traceContexts.getIfAvailable(com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext::none));
	}

	@Bean
	SchedulePlaceEnrichmentUseCase schedulePlaceEnrichmentUseCase(
			PlaceEnrichmentSchedulingPersistencePort persistence,
			ObjectProvider<MeterRegistry> registries, Environment environment, PlaceEnrichmentRuntimeReadiness readiness) {
		MeterRegistry registry = registries.getIfAvailable();
		PlaceEnrichmentObservation observation = registry == null
				? PlaceEnrichmentObservation.noop()
				: new MicrometerPlaceEnrichmentObservation(registry);
		return new PlaceEnrichmentSchedulingService(persistence, observation,
				environment.getProperty("pinpop.place-enrichment.map-first-admission-enabled", Boolean.class, false) ? 2 : 1,
                readiness.descriptionReady());
	}
}
