package com.pinpop.auth.bootstrap.account;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Worker flag guard that rejects Spring's broader boolean aliases. */
final class AuthOperationsEnabledCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		String auth = exactFlag(context, "pinpop.auth.enabled");
		String operations = exactFlag(context, "pinpop.auth.operations-enabled");
		return "true".equals(auth) && "true".equals(operations);
	}

	private static String exactFlag(ConditionContext context, String property) {
		String value = context.getEnvironment().getProperty(property, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(
					property + " must be exact lowercase true or false");
		}
		return value;
	}
}
