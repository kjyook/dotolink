package com.pinpop.placeenrichment.worker.consumer;

import java.time.Duration;
import java.util.Objects;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;

/** Probes a held delivery at exact five-second intervals before explicit NACK. */
public final class PlaceEnrichmentConsumerHoldRecovery {

	public static final Duration COOLDOWN = Duration.ofSeconds(5);

	private final PlaceEnrichmentConsumerPrerequisites prerequisites;

	private final PlaceEnrichmentConsumerReadiness readiness;

	private final Sleeper sleeper;

	public PlaceEnrichmentConsumerHoldRecovery(
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness) {
		this(prerequisites, readiness, duration -> {
			Thread.sleep(duration.toMillis());
		});
	}

	public PlaceEnrichmentConsumerHoldRecovery(
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness,
			Sleeper sleeper) {
		this.prerequisites = Objects.requireNonNull(prerequisites, "prerequisites");
		this.readiness = Objects.requireNonNull(readiness, "readiness");
		this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
	}

	public boolean awaitReady(HoldReason initialReason) {
        return awaitReady(initialReason,"place-enrichment.v1");
    }
    public boolean awaitReady(HoldReason initialReason,String profile) {
        boolean neutral="naver-direct-enrichment.v1".equals(profile);
		this.readiness.down(initialReason);
        int probes=0;
		while (!neutral||probes++<1){
			try {
				this.sleeper.sleep(COOLDOWN);
			}
			catch (InterruptedException failure) {
				Thread.currentThread().interrupt();
				this.readiness.down(HoldReason.UNEXPECTED_INTERNAL);
				return false;
			}
			PlaceEnrichmentConsumerPrerequisites.Check check;
			try {
				check = this.prerequisites.check(profile);
			}
			catch (RuntimeException failure) {
				this.readiness.down(HoldReason.UNEXPECTED_INTERNAL);
				continue;
			}
			if (check.ready()) {
				return true;
			}
			this.readiness.down(check.reason());
		}
        return false;
	}

	@FunctionalInterface
	public interface Sleeper {

		void sleep(Duration duration) throws InterruptedException;
	}
}
