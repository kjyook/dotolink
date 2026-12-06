package com.pinpop.auth.bootstrap.login;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Exact lower-case gate that prevents secret resolution while interactive login is off. */
final class AuthLoginEnabledCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		return exact(context, "pinpop.auth.enabled")
				&& exact(context, "pinpop.auth.serving-enabled")
				&& exact(context, "PINPOP_KAKAO_LOGIN_ENABLED");
	}

	static boolean exact(ConditionContext context, String key) {
		String value = context.getEnvironment().getProperty(key, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(
					key + " must be exact lowercase true or false");
		}
		return "true".equals(value);
	}
}
