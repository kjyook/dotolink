package com.pinpop.auth.infrastructure.observability;

import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Resolves only the low-cardinality channel for a current authenticated session. */
public final class AuthSessionChannelResolver {

	private final JdbcClient jdbc;

	public AuthSessionChannelResolver(JdbcClient jdbc) {
		this.jdbc = java.util.Objects.requireNonNull(jdbc, "JDBC client is required");
	}

    public Optional<Context> resolveContext(UUID sessionId) {
        if (sessionId == null) return Optional.empty();
        try {
            return this.jdbc.sql("""
                    select s.client_kind, i.provider from pinpop.auth_sessions s
                    join pinpop.auth_oauth_identities i on i.user_id=s.user_id where s.id=:id
                    """).param("id", sessionId).query((rows, n) -> new Context(
                        Channel.valueOf(rows.getString("client_kind")), rows.getString("provider"))).optional();
        } catch (RuntimeException ignored) { return Optional.empty(); }
    }
    public record Context(Channel channel, String provider) { }

	public Optional<Channel> resolve(UUID sessionId) {
		if (sessionId == null) {
			return Optional.empty();
		}
		try {
			return this.jdbc.sql("select client_kind from pinpop.auth_sessions where id = :id")
					.param("id", sessionId).query(String.class).optional()
					.flatMap(value -> switch (value) {
						case "WEB" -> Optional.of(Channel.WEB);
						case "NATIVE" -> Optional.of(Channel.NATIVE);
						default -> Optional.empty();
					});
		}
		catch (RuntimeException ignored) {
			// Channel enrichment cannot become an additional withdrawal dependency.
			return Optional.empty();
		}
	}
}
