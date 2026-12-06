package com.pinpop.extraction.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Offline authenticated boundary for legacy extraction HTTP contract tests. */
@TestConfiguration(proxyBeanMethods = false)
public class AuthenticatedSyncExtractionTestConfiguration {
	@Bean @Primary
	AuthRuntimeSettings authenticatedExtractionSettings() {
		return new AuthRuntimeSettings(true, true, false, false, false,
				"http://localhost:3000", "terms-v1", "privacy-v1", "");
	}

	@Bean @Primary
	ResolveSessionUseCase authenticatedExtractionSession() {
		UUID owner = UUID.fromString("00000000-0000-4000-8000-000000000101");
		UUID session = UUID.fromString("00000000-0000-4000-8000-000000000102");
		return command -> new ResolveSessionUseCase.AccessSession(
				RequestPrincipal.user(owner, session), ResolveSessionUseCase.Channel.NATIVE,
				ResolveSessionUseCase.State.ACTIVE, false);
	}

	@Bean @Primary
	SyncExtractionAdmission permissiveSyncExtractionAdmission() {
		SyncExtractionAdmission admission = mock(SyncExtractionAdmission.class);
		SyncExtractionAdmission.Lease lease = mock(SyncExtractionAdmission.Lease.class);
		when(lease.enterProviderBoundary()).thenReturn(
				mock(SyncExtractionAdmission.ProviderBoundary.class));
		when(admission.admit(any(), any(), any())).thenReturn(lease);
		return admission;
	}
}
