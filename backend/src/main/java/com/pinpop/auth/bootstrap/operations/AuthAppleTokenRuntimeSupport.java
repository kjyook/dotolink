package com.pinpop.auth.bootstrap.operations;

import com.pinpop.auth.bootstrap.login.AppleLoginSettings;
import com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Retained token capability is checked even when new Apple admission is disabled. */
public final class AuthAppleTokenRuntimeSupport {
    private AuthAppleTokenRuntimeSupport() { }

    public static JdbcAppleTokenReferenceReader referenceReader(JdbcClient jdbc, Environment environment) {
        var keys = AuthKeyringIds.apple(environment);
        return new JdbcAppleTokenReferenceReader(jdbc, keys.active(), keys.readable());
    }
    public static HealthIndicator healthIndicator(JdbcAppleTokenReferenceReader reader, AppleLoginSettings settings) {
        return () -> {
            try {
                var refs = reader.read();
                boolean ready = refs.total() == 0 || settings.credential() != null && refs.unreadable() == 0;
                return (ready ? Health.up() : Health.down()).withDetail("unreadableReferences", refs.unreadable()).build();
            } catch (RuntimeException failure) { return Health.down().withDetail("reason", "storage-unavailable").build(); }
        };
    }
}
