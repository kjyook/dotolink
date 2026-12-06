package com.pinpop.auth.bootstrap.login;

import com.pinpop.auth.api.login.KakaoNativeLoginController;
import com.pinpop.auth.application.port.in.login.KakaoNativeLoginUseCase;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.login.KakaoLoginCompletionService;
import com.pinpop.auth.application.service.login.KakaoNativeLoginService;
import com.pinpop.auth.application.service.login.LoginAttemptService;
import com.pinpop.auth.application.service.login.LoginRuntimeConfiguration;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;

@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(KakaoNativeLoginController.class)
public class KakaoNativeLoginBootstrapConfiguration {
    @Bean KakaoNativeLoginController.HttpSettings kakaoNativeHttpSettings(AuthRuntimeSettings runtime) {
        return new KakaoNativeLoginController.HttpSettings(runtime.enabled() && runtime.loginEnabled(),
                runtime.nativeEnabled());
    }
    @Bean
    @Conditional(AuthLoginEnabledCondition.class)
    KakaoNativeLoginUseCase kakaoNativeLoginUseCase(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthCryptoPort crypto, OAuthLoginProviderPort provider, IssueSessionUseCase sessions,
            LoginRuntimeConfiguration configuration, KakaoNativeLoginController.HttpSettings settings,
            ObjectProvider<AuthObservationPort> observations) {
        return new KakaoNativeLoginService(new LoginAttemptService(transactions, persistence, crypto, provider, configuration),
                new KakaoLoginCompletionService(transactions, persistence, crypto, sessions, configuration,
                        observations.getIfAvailable(() -> ignored -> { })),
                transactions, persistence, crypto, provider,
                () -> settings.enabled() && settings.nativeEnabled());
    }
}
