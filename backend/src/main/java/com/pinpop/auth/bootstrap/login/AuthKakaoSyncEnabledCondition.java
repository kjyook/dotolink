package com.pinpop.auth.bootstrap.login;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Prevents creation and resolution of the provider-policy contributor while Sync is off. */
final class AuthKakaoSyncEnabledCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		return AuthLoginEnabledCondition.exact(context, "PINPOP_KAKAO_SYNC_ENABLED");
	}
}
