package com.pinpop.auth.bootstrap.account;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Exact API account capability conditions, independent of bean discovery order. */
final class AuthApiAccountConditions {

	private AuthApiAccountConditions() {
	}

	static boolean flag(ConditionContext context, String key) {
		String value = context.getEnvironment().getProperty(key, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(
					key + " must be exact lowercase true or false");
		}
		return "true".equals(value);
	}
}

final class AuthApiServingAccountCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		return AuthApiAccountConditions.flag(context, "pinpop.auth.enabled")
				&& AuthApiAccountConditions.flag(context, "pinpop.auth.serving-enabled");
	}
}

final class AuthApiUnlinkIngressCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		return AuthApiAccountConditions.flag(context, "pinpop.auth.enabled")
				&& AuthApiAccountConditions.flag(context,
						"pinpop.auth.kakao.unlink-ingress-enabled");
	}
}

final class AuthApiKakaoCredentialCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		boolean enabled = AuthApiAccountConditions.flag(context, "pinpop.auth.enabled");
		boolean serving = AuthApiAccountConditions.flag(context,
				"pinpop.auth.serving-enabled");
		boolean ingress = AuthApiAccountConditions.flag(context,
				"pinpop.auth.kakao.unlink-ingress-enabled");
		return enabled && (serving || ingress);
	}
}
