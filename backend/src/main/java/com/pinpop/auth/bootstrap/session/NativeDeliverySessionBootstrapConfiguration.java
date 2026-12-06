package com.pinpop.auth.bootstrap.session;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.service.session.NativeDeliverySessionService;
import com.pinpop.auth.application.service.session.SessionPolicy;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

@ApiRuntime
@ConditionalOnBean(AuthSessionPersistencePort.class)
@ConditionalOnProperty(name = "pinpop.extraction-jobs.enabled", havingValue = "true")
public class NativeDeliverySessionBootstrapConfiguration {

	@Bean
	CheckNativeDeliverySessionUseCase checkNativeDeliverySessionUseCase(
			AuthSessionPersistencePort sessions, AuthRuntimeSettings settings) {
		return new NativeDeliverySessionService(sessions,
				new SessionPolicy(settings.termsVersion(), settings.privacyVersion()));
	}
}
