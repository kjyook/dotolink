package com.pinpop.placeenrichment.bootstrap.outbox;

import java.util.Locale;
import java.util.Objects;

import org.springframework.core.env.Environment;

/** Closed role flags; profile admission and processing have independent shutdown boundaries. */
record PlaceEnrichmentFeatureFlags(
		boolean scheduling, boolean relay, boolean consumer, boolean tavily,
		boolean mapFirstAdmission, boolean mapFirstWorker,
        boolean naverDirectAdmission, boolean naverDirectWorker, boolean naverDirectQuery) {

	private static final String PREFIX = "pinpop.place-enrichment.";

	static PlaceEnrichmentFeatureFlags from(Environment environment) {
		Objects.requireNonNull(environment, "environment");
		return new PlaceEnrichmentFeatureFlags(
				read(environment, "scheduling-enabled"),
				read(environment, "relay-enabled"),
				read(environment, "consumer-enabled"),
				read(environment, "tavily.enabled"),
				read(environment, "map-first-admission-enabled"),
				read(environment, "map-first-worker-enabled"),
                readClosed(environment, "naver-direct-admission-enabled"),
                readClosed(environment, "naver-direct-worker-enabled"),
                readClosed(environment, "naver-direct-query-enabled"));
	}

    private static boolean readClosed(Environment environment,String suffix) {
        String value=environment.getProperty(PREFIX+suffix,"false");
        return switch(value) { case "true" -> true; case "false" -> false;
            default -> throw new IllegalStateException("invalid neutral enrichment feature flag"); };
    }

	private static boolean read(Environment environment, String suffix) {
		String name = PREFIX + suffix;
		String raw = environment.getProperty(name);
		if (raw == null) {
			return false;
		}
		return switch (raw.toLowerCase(Locale.ROOT)) {
			case "true" -> true;
			case "false" -> false;
			default -> throw new IllegalStateException(
					"invalid place enrichment feature flag: " + name);
		};
	}
}
