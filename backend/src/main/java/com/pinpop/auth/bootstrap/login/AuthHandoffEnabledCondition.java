package com.pinpop.auth.bootstrap.login;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

final class AuthHandoffEnabledCondition implements Condition {
    @Override public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return AuthLoginEnabledCondition.exact(context, "pinpop.auth.enabled")
                && AuthLoginEnabledCondition.exact(context, "pinpop.auth.serving-enabled");
    }
}
