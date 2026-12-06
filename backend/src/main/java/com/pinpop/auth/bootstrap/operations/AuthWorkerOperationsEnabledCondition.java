package com.pinpop.auth.bootstrap.operations;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Mirrors the approved Worker capability gate without depending on bean discovery order. */
final class AuthWorkerOperationsEnabledCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		return exact(context, "pinpop.auth.enabled")
				&& exact(context, "pinpop.auth.operations-enabled");
	}

	private static boolean exact(ConditionContext context, String property) {
		String value = context.getEnvironment().getProperty(property, "false");
		if (!"true".equals(value) && !"false".equals(value)) {
			throw new IllegalArgumentException(
					property + " must be exact lowercase true or false");
		}
		return "true".equals(value);
	}
}
