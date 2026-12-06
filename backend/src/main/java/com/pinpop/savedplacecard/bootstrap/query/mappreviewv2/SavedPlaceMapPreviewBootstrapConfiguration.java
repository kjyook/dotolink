package com.pinpop.savedplacecard.bootstrap.query.mappreviewv2;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.bootstrap.database.mappreviewv2.SavedPlaceMapPreviewReadiness;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Flagless API/no-profile composition for the map-preview read graph. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SavedPlaceMapPreviewBootstrapConfiguration {

	@Bean
	SavedPlaceMapPreviewRuntimeState savedPlaceMapPreviewRuntimeState(
			SavedPlaceMapPreviewReadiness readiness) {
		return new SavedPlaceMapPreviewRuntimeState(readiness);
	}

	@Bean
	SavedPlaceMapPreviewGraphActivator savedPlaceMapPreviewGraphActivator(
			Environment environment,
			ObjectProvider<ResolveSessionUseCase> sessions,
			ObjectProvider<JdbcClient> jdbcClients,
			SavedPlaceMapPreviewRuntimeState runtimeState,
			ConfigurableListableBeanFactory beanFactory) {
		return new SavedPlaceMapPreviewGraphActivator(
				environment, sessions, jdbcClients, runtimeState, beanFactory);
	}
}
