package com.pinpop.savedplacecard.bootstrap.query.mappreviewv2;

import java.time.Clock;
import java.util.List;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository;
import com.pinpop.savedplacecard.application.service.query.mappreviewv2.SavedPlaceMapPreviewQueryService;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.AesGcmSavedPlaceMapPreviewCursorAdapter;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.JdbcSavedPlaceMapPreviewQueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.SavedPlaceMapPreviewCursorKeyring;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Registers the SELECT-only graph when the existing Auth/JDBC prerequisites are present. */
final class SavedPlaceMapPreviewGraphActivator implements SmartInitializingSingleton {

	private static final List<String> GRAPH_BEAN_NAMES = List.of(
			"savedPlaceMapPreviewCursorKeyring",
			"savedPlaceMapPreviewCursorPort",
			"savedPlaceMapPreviewQueryRepository",
			"listSavedPlaceMapPreviewsUseCase");

	private final Environment environment;
	private final ObjectProvider<ResolveSessionUseCase> sessions;
	private final ObjectProvider<JdbcClient> jdbcClients;
	private final SavedPlaceMapPreviewRuntimeState runtimeState;
	private final ConfigurableListableBeanFactory beanFactory;

	SavedPlaceMapPreviewGraphActivator(
			Environment environment,
			ObjectProvider<ResolveSessionUseCase> sessions,
			ObjectProvider<JdbcClient> jdbcClients,
			SavedPlaceMapPreviewRuntimeState runtimeState,
			ConfigurableListableBeanFactory beanFactory) {
		this.environment = environment;
		this.sessions = sessions;
		this.jdbcClients = jdbcClients;
		this.runtimeState = runtimeState;
		this.beanFactory = beanFactory;
	}

	@Override
	public void afterSingletonsInstantiated() {
		ResolveSessionUseCase session = unique(this.sessions);
		JdbcClient jdbc = unique(this.jdbcClients);
		if (session == null || jdbc == null) {
			return;
		}
		try {
			SavedPlaceMapPreviewCursorKeyring keyring =
					SavedPlaceMapPreviewCursorKeyring.parse(
							this.environment.getProperty(
									"pinpop.saved-place-card-query.cursor.keys"),
							this.environment.getProperty(
									"pinpop.saved-place-card-query.cursor.active-kid"));
			SavedPlaceMapPreviewCursorPort cursors =
					new AesGcmSavedPlaceMapPreviewCursorAdapter(keyring, Clock.systemUTC());
			SavedPlaceMapPreviewQueryRepository repository =
					new JdbcSavedPlaceMapPreviewQueryAdapter(jdbc);
			SavedPlaceMapPreviewQueryService useCase =
					new SavedPlaceMapPreviewQueryService(repository, cursors);
			if (GRAPH_BEAN_NAMES.stream().anyMatch(this.beanFactory::containsBean)) {
				return;
			}
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(0), keyring);
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(1), cursors);
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(2), repository);
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(3), useCase);
			this.runtimeState.activate();
		}
		catch (RuntimeException unavailable) {
			// Missing or malformed reused key material leaves only the closed 503 route shell.
		}
	}

	private static <T> T unique(ObjectProvider<T> provider) {
		try {
			return provider.getIfUnique();
		}
		catch (RuntimeException unavailable) {
			return null;
		}
	}
}
