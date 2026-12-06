package com.pinpop.extractionjob.application.port.out;

import java.time.Instant;
import java.util.UUID;

/** Direct push-delivery capability without provider-specific application vocabulary. */
@FunctionalInterface
public interface ExtractionPushGateway {

	Response send(Request request);

	record Request(String deviceToken, String environment, String bundleId,
			UUID deliveryId, String collapseId, String eventType, String resumeId,
			Instant expiresAt,boolean existingOnly) {
        public Request(String token,String environment,String bundle,UUID delivery,String collapse,String type,String resume,Instant expiry){this(token,environment,bundle,delivery,collapse,type,resume,expiry,false);}
    }

	record Response(int status, String reason, Instant retryAfter) {
		public Response(int status, String reason) { this(status, reason, null); }
	}
}
