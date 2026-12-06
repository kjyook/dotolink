package com.pinpop.placeenrichment.application.port.out.messaging;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Outbound capability for one mandatory, persistent place-enrichment message.
 * The transport owns the fixed confirm-plus-return deadline and never infers success.
 */
public interface PlaceEnrichmentMessagePublisherPort {

	Duration DECISION_TIMEOUT = Duration.ofSeconds(5);

	PublishResult publish(PublishRequest request, Route route);

	enum Route {
		PRIMARY,
		RETRY_60_SECONDS
	}

	enum PublishResult {
		CONFIRMED("NONE"),
		PUBLISH_NACK("PUBLISH_NACK"),
		PUBLISH_RETURNED("PUBLISH_RETURNED"),
		PUBLISH_TIMEOUT("PUBLISH_TIMEOUT"),
		PUBLISH_UNKNOWN("PUBLISH_UNKNOWN");

		private final String telemetryReason;

		PublishResult(String telemetryReason) {
			this.telemetryReason = telemetryReason;
		}

		public boolean confirmed() {
			return this == CONFIRMED;
		}

		public String telemetryReason() {
			return this.telemetryReason;
		}
	}

    record PublishRequest(UUID jobId,String providerPlaceId,Instant requestedAt,String profile,String originTraceparent) {
        public PublishRequest(UUID jobId,String providerPlaceId,Instant requestedAt,String profile){this(jobId,providerPlaceId,requestedAt,profile,null);}
        public PublishRequest withTraceparent(String value){return new PublishRequest(jobId,providerPlaceId,requestedAt,profile,value);}
        public PublishRequest(UUID jobId,String providerPlaceId,Instant requestedAt) {
            this(jobId,providerPlaceId,requestedAt,"place-enrichment.v1");
        }
        public static PublishRequest neutral(UUID jobId,Instant requestedAt) {
            return new PublishRequest(jobId,null,requestedAt,"naver-direct-enrichment.v1");
        }
        public static PublishRequest shared(UUID jobId,Instant requestedAt) {
            return new PublishRequest(jobId,null,requestedAt,"shared-place-enrichment.v1");
        }
        public PublishRequest {
            originTraceparent=com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.normalize(originTraceparent);
            Objects.requireNonNull(jobId);Objects.requireNonNull(requestedAt);
            if(!java.util.Set.of("place-enrichment.v1","naver-direct-enrichment.v1","shared-place-enrichment.v1").contains(profile)
                    || (!"place-enrichment.v1".equals(profile)?providerPlaceId!=null
                        :providerPlaceId==null||!providerPlaceId.matches("[0-9]{1,32}")) || requestedAt.getNano()!=0)
                throw new IllegalArgumentException("invalid enrichment message identity");
        }
    }
}
