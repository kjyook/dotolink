package com.pinpop.placeenrichment.bootstrap.outbox;

import java.util.Map;
import java.util.Objects;

import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopologyReadiness.StreamQueueFeatureFlagProbe;

import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

/** Rabbit 3.12+ makes stream_queue a required feature flag, so version proves it enabled. */
public final class RabbitStreamQueueFeatureFlagProbe
		implements StreamQueueFeatureFlagProbe {

	private final ConnectionFactory connections;

	public RabbitStreamQueueFeatureFlagProbe(ConnectionFactory connections) {
		this.connections = Objects.requireNonNull(connections, "connections");
	}

	@Override
	public boolean streamQueueEnabled() {
		try (Connection connection = this.connections.createConnection()) {
			Map<String, Object> properties = connection.getDelegate().getServerProperties();
			Object versionValue = properties.get("version");
			if (versionValue == null) {
				return false;
			}
			String version = versionValue.toString();
			String[] parts = version.split("\\.", 3);
			if (parts.length < 2) {
				return false;
			}
			int major = Integer.parseInt(parts[0]);
			int minor = Integer.parseInt(parts[1]);
			return major > 3 || (major == 3 && minor >= 12);
		}
		catch (RuntimeException failure) {
			return false;
		}
	}
}
