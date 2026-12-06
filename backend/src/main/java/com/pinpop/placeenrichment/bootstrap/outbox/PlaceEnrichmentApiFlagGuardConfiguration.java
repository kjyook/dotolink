package com.pinpop.placeenrichment.bootstrap.outbox;

import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.core.env.Environment;

/** API/no-profile permits only the default-off graph or scheduling alone. */
@ApiRuntime
public class PlaceEnrichmentApiFlagGuardConfiguration {

	public PlaceEnrichmentApiFlagGuardConfiguration(Environment environment) {
        if(environment.getProperty("pinpop.shared-place-enrichment.deferred-v2-enabled",Boolean.class,false)
                && (!environment.getProperty("pinpop.shared-place-enrichment.enabled",Boolean.class,false)
                    || !environment.getProperty("pinpop.saved-place-card.enrichment-intents.query-enabled",Boolean.class,false)))
            throw new IllegalStateException("deferred enrichment requires shared capability and intent runtime");

		PlaceEnrichmentFeatureFlags flags = PlaceEnrichmentFeatureFlags.from(environment);
		if (flags.relay() || flags.consumer() || flags.tavily() || flags.mapFirstWorker()
				|| flags.mapFirstAdmission() && !flags.scheduling()
                || flags.naverDirectWorker() || flags.naverDirectAdmission() && !flags.scheduling()) {
			throw new IllegalStateException(
					"API runtime forbids place enrichment relay, consumer and Tavily flags");
		}
	}
}
