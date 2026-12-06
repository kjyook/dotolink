package com.pinpop.extractionjob.worker.push;

import java.time.Instant;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.UUID;

/** Direct APNs transport seam. Tests supply a loopback implementation. */
@FunctionalInterface
public interface ApnsTransport {

	Response send(Request request);

    default CompletableFuture<Response> sendRetention(RetentionRequest request, Duration timeout) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("retention APNs unavailable"));
    }

    record RetentionRequest(String deviceToken, String environment, String bundleId, UUID apnsId,
        String title, String body, String locator) {
        @Override public String toString() { return "RetentionRequest[redacted]"; }
    }

	record Request(String deviceToken, String environment, String bundleId,
			UUID apnsId, String collapseId, String eventType, String resumeId,
			Instant expiresAt,boolean existingOnly) {
        public Request(String token,String environment,String bundle,UUID id,String collapse,String event,String resume,Instant expiry){this(token,environment,bundle,id,collapse,event,resume,expiry,false);}
    }

	record Response(int status, String reason, Instant retryAfter) {
		public Response(int status, String reason) { this(status, reason, null); }
	}
}
