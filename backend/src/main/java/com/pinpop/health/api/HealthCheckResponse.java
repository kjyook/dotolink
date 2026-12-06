package com.pinpop.health.api;

public record HealthCheckResponse(
		String service,
		String status
) {
}
