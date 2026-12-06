package com.pinpop.auth.bootstrap.login;

import java.net.http.HttpClient;
import java.time.Duration;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.api.login.AppleLoginController;
import com.pinpop.auth.application.port.in.login.AppleNativeLoginUseCase;
import com.pinpop.auth.application.port.in.login.AppleRevocationReadiness;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.oauth.AppleLoginProviderPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.login.AppleNativeLoginService;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.auth.infrastructure.apple.login.JdkAppleLoginAdapter;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(AppleLoginController.class)
public class AppleLoginBootstrapConfiguration {

    @Bean AppleLoginController.HttpSettings appleHttpSettings(AuthRuntimeSettings runtime, AppleLoginSettings settings,
            ObjectProvider<AppleRevocationReadiness> revocation) {
        return new AppleLoginController.HttpSettings(runtime.enabled(), runtime.nativeEnabled(), settings.enabled(),
                runtime.termsVersion(), runtime.privacyVersion(), () -> {
                    AppleRevocationReadiness ready = revocation.getIfAvailable();
                    return ready != null && ready.ready();
                });
    }

    @Bean
    @Conditional(AuthHandoffEnabledCondition.class)
    AppleNativeLoginUseCase appleNativeLoginUseCase(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthCryptoPort crypto, AuthRuntimeSettings runtime, AppleLoginSettings settings,
            ObjectProvider<AppleRevocationReadiness> revocation, ObjectProvider<AuthObservationPort> observations) {
        AppleLoginProviderPort provider = settings.credential() == null
                ? (code, token, nonce, now) -> { throw new AppleLoginProviderPort.ProviderFailure(true); }
                : new JdkAppleLoginAdapter(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(HttpClient.Redirect.NEVER).build(), settings.credential());
        return new AppleNativeLoginService(transactions, persistence, crypto, provider, () -> {
            AppleRevocationReadiness readiness = revocation.getIfAvailable();
            return runtime.enabled() && runtime.nativeEnabled() && settings.enabled() && readiness != null && readiness.ready();
        }, observations.getIfAvailable(() -> ignored -> { }));
    }
}
