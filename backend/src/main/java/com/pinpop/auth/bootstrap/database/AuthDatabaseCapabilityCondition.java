package com.pinpop.auth.bootstrap.database;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Gates the whole database configuration on the capability decision.
 *
 * <p>This has to be a condition rather than a runtime check inside the beans. The contract is that
 * a capability-off process holds no DataSource, no pool, no {@code JdbcClient}, no transaction
 * manager and no database health contributor, and that it makes no connection attempt. A bean that
 * exists but declines to work would still be a bean, and a pool that exists but is never asked for
 * a connection still validates its endpoint at construction.
 *
 * <p>Only the four booleans are read here. The endpoint and the credential are bound when the
 * configuration is actually created, so a capability-off boot never resolves, logs or validates the
 * secret properties.
 */
final class AuthDatabaseCapabilityCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		Environment environment = context.getEnvironment();
		return AuthDatabaseCapability.isEnabled(
				AuthRuntimeRole.from(environment),
				flag(environment, "pinpop.auth.enabled"),
				flag(environment, "pinpop.auth.serving-enabled"),
				flag(environment, "pinpop.auth.kakao.unlink-ingress-enabled"),
				flag(environment, "pinpop.auth.operations-enabled"),
				flag(environment, "pinpop.extraction-jobs.enabled")
                        || flag(environment, "pinpop.paid-extraction.enabled"),
                flag(environment, "pinpop.announcements.enabled")
                        || flag(environment, "pinpop.support.enabled")
                        || flag(environment, "pinpop.support.ops-enabled"),
                flag(environment, "pinpop.support.delivery-enabled")
                        || flag(environment, "pinpop.support.maintenance-enabled")
		);
	}

	private static boolean flag(Environment environment, String key) {
		return Boolean.TRUE.equals(environment.getProperty(key, Boolean.class, Boolean.FALSE));
	}

}
