package com.pinpop.auth.bootstrap.session;

import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.RebindCsrfUseCase;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.session.SessionAccessService;
import com.pinpop.auth.application.service.session.SessionCsrfService;
import com.pinpop.auth.application.service.session.SessionIssuanceService;
import com.pinpop.auth.application.service.session.SessionLifecycleService;
import com.pinpop.auth.application.service.session.SessionPolicy;
import com.pinpop.auth.application.service.session.SessionRefreshService;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

/** Composes framework-free session services only where the auth database exists. */
@ApiRuntime
@ConditionalOnBean(AuthPersistencePort.class)
@ConditionalOnProperty(name = {
		"pinpop.auth.enabled",
		"pinpop.auth.serving-enabled"
}, havingValue = "true")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AuthSessionBootstrapConfiguration {

	@Bean
	SessionPolicy sessionPolicy(AuthRuntimeSettings settings) {
		return new SessionPolicy(settings.termsVersion(), settings.privacyVersion());
	}

	@Bean
	SessionAccessService resolveSessionUseCase(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			AuthCryptoPort crypto, SessionPolicy policy) {
		return new SessionAccessService(transactions, persistence, sessions, crypto, policy);
	}

	@Bean
	IssueSessionUseCase issueSessionUseCase(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			AuthCryptoPort crypto) {
		return new SessionIssuanceService(transactions, persistence, sessions, crypto);
	}

	@Bean
	RefreshSessionUseCase refreshSessionUseCase(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			AuthCryptoPort crypto, SessionPolicy policy,
            com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort unlink,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort> apple,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.application.port.out.observation.AuthObservationPort> observations) {
        var grants = new com.pinpop.auth.application.service.session.AppleSessionGrantService(transactions, persistence,
                sessions, unlink, crypto, apple.getIfAvailable(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort::unavailable),
                observations.getIfAvailable(() -> ignored -> { }));
        return new SessionRefreshService(transactions, persistence, sessions, crypto, policy, grants);
	}

	@Bean
	RebindCsrfUseCase rebindCsrfUseCase(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			AuthCryptoPort crypto) {
		return new SessionCsrfService(transactions, persistence, sessions, crypto);
	}

	@Bean
	SessionLifecycleService sessionLifecycleService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			SessionPolicy policy) {
		return new SessionLifecycleService(transactions, persistence, sessions, policy);
	}

}
