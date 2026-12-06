package com.pinpop.auth.bootstrap.login;

import com.pinpop.auth.application.port.in.login.AppleRevocationReadiness;

import com.pinpop.auth.api.login.AuthLoginController;
import com.pinpop.auth.api.login.AuthLoginHandoffController;
import com.pinpop.auth.application.port.in.login.ExchangeNativeTicketUseCase;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.login.LoginRuntimeConfiguration;
import com.pinpop.auth.application.service.login.NativeTicketService;
import com.pinpop.auth.application.service.login.SignupContinuationService;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.auth.infrastructure.kakao.login.JdkKakaoLoginAdapter;
import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;


/** Common handoff readers remain composed while a provider stops accepting new logins. */
@ApiRuntime
@Conditional(AuthHandoffEnabledCondition.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(AuthLoginHandoffController.class)
public class AuthHandoffBootstrapConfiguration {

    @Bean
    LoginRuntimeConfiguration loginRuntimeConfiguration(Environment environment, AuthRuntimeSettings runtime,
            ObjectProvider<AppleRevocationReadiness> revocation) {
        AuthLoginSettings kakao = runtime.loginEnabled() ? AuthLoginSettings.from(environment, runtime) : null;
        boolean appleEnabled = "true".equals(environment.getProperty("PINPOP_APPLE_LOGIN_ENABLED", "false"));
        return new LoginRuntimeConfiguration(runtime.nativeEnabled(), runtime.syncEnabled(),
                runtime.termsVersion(), runtime.privacyVersion(),
                kakao == null ? null : kakao.policyDescriptor().termsTag(),
                kakao == null ? null : kakao.policyDescriptor().privacyTag(), runtime.loginEnabled(), () -> {
                    AppleRevocationReadiness ready = revocation.getIfAvailable();
                    return appleEnabled && ready != null && ready.ready();
                });
    }

	@Bean
	SignupContinuationUseCase signupContinuationUseCase(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthHandoffPersistencePort handoffs,
			AuthCryptoPort crypto, IssueSessionUseCase sessions,
			SessionCookieProjectionUseCase cookies,
			LoginRuntimeConfiguration configuration,
			ObjectProvider<AuthObservationPort> observations) {
		return new SignupContinuationService(transactions, persistence, handoffs, crypto,
				sessions, cookies, configuration, observation(observations));
	}
	@Bean
	ExchangeNativeTicketUseCase exchangeNativeTicketUseCase(
			AuthTransactionPort transactions, AuthPersistencePort persistence,
			AuthHandoffPersistencePort handoffs, AuthCryptoPort crypto,
			IssueSessionUseCase sessions, LoginRuntimeConfiguration configuration,
			ObjectProvider<AuthObservationPort> observations) {
		return new NativeTicketService(transactions, persistence, handoffs, crypto,
				sessions, configuration, observation(observations));
	}
    private static AuthObservationPort observation(ObjectProvider<AuthObservationPort> observations) {
        return observations.getIfAvailable(() -> ignored -> { });
    }
}
