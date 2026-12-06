package com.pinpop.placeenrichment.bootstrap.outbox;

import com.pinpop.runtime.bootstrap.WorkerRuntime;

import org.springframework.core.env.Environment;

/** Worker permits ----, -R--, --CT or -RCT and rejects every partial combination. */
@WorkerRuntime
public class PlaceEnrichmentWorkerFlagGuardConfiguration {

	public PlaceEnrichmentWorkerFlagGuardConfiguration(Environment environment) {
        if(environment.getProperty("pinpop.shared-place-enrichment.deferred-v2-enabled",Boolean.class,false)
                && (!environment.getProperty("pinpop.shared-place-enrichment.enabled",Boolean.class,false)
                    || environment.getProperty("pinpop.place-enrichment.consumer-enabled",Boolean.class,false) && !environment.getProperty("pinpop.saved-place-card.enrichment-intents.drainer-enabled",Boolean.class,false)))
            throw new IllegalStateException("deferred enrichment requires shared capability and intent runtime");

		PlaceEnrichmentFeatureFlags flags = PlaceEnrichmentFeatureFlags.from(environment);
		if (flags.scheduling() || flags.tavily() != flags.consumer() || flags.mapFirstAdmission()
				|| flags.mapFirstWorker() && (!flags.consumer() || !flags.tavily())
                || flags.naverDirectAdmission() || flags.naverDirectQuery() || flags.naverDirectWorker() && !flags.consumer()) {
			throw new IllegalStateException(
					"invalid Worker place enrichment feature flag combination");
		}
	}
}
