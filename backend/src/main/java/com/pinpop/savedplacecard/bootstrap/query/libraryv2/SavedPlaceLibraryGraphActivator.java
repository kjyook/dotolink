package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import java.time.Clock;
import java.util.List;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryObservationPort;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryReadTransactionPort;
import com.pinpop.savedplacecard.application.service.query.libraryv2.SavedPlaceLibraryQueryService;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2CatalogReadiness;
import com.pinpop.savedplacecard.infrastructure.query.libraryv2.AesGcmSavedPlaceLibraryCursorAdapter;
import com.pinpop.savedplacecard.infrastructure.query.libraryv2.JdbcSavedPlaceLibraryQueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.libraryv2.SavedPlaceLibraryCursorKeyring;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Activates the business graph only after exact auth/database/catalog startup readiness. */
final class SavedPlaceLibraryGraphActivator implements SmartInitializingSingleton {

	private static final List<String> GRAPH_BEAN_NAMES = List.of(
			"savedPlaceLibraryCursorKeyring",
			"savedPlaceLibraryCursorPort",
			"savedPlaceLibraryQueryRepository",
			"savedPlaceLibraryReadTransactionPort",
			"savedPlaceLibraryCardsUseCase");

	private final SavedPlaceLibrarySettings settings;
	private final AuthRuntimeSettings auth;
	private final Environment environment;
	private final ObjectProvider<ResolveSessionUseCase> sessions;
	private final ObjectProvider<JdbcClient> jdbcClients;
	private final ObjectProvider<JdbcTransactionManager> transactionManagers;
	private final ObjectProvider<HealthIndicator> databaseReadiness;
	private final ObjectProvider<SavedPlaceLibraryV2CatalogReadiness> catalogReadiness;
	private final SavedPlaceLibraryRuntimeState runtimeState;
	private final ConfigurableListableBeanFactory beanFactory;

	SavedPlaceLibraryGraphActivator(
			SavedPlaceLibrarySettings settings,
			AuthRuntimeSettings auth,
			Environment environment,
			ObjectProvider<ResolveSessionUseCase> sessions,
			ObjectProvider<JdbcClient> jdbcClients,
			ObjectProvider<JdbcTransactionManager> transactionManagers,
			ObjectProvider<HealthIndicator> databaseReadiness,
			ObjectProvider<SavedPlaceLibraryV2CatalogReadiness> catalogReadiness,
			SavedPlaceLibraryRuntimeState runtimeState,
			ConfigurableListableBeanFactory beanFactory) {
		this.settings = settings;
		this.auth = auth;
		this.environment = environment;
		this.sessions = sessions;
		this.jdbcClients = jdbcClients;
		this.transactionManagers = transactionManagers;
		this.databaseReadiness = databaseReadiness;
		this.catalogReadiness = catalogReadiness;
		this.runtimeState = runtimeState;
		this.beanFactory = beanFactory;
	}

	@Override
	public void afterSingletonsInstantiated() {
		if (!this.settings.enabled()) {
			return;
		}
		if (!this.auth.enabled()) {
			throw unavailable();
		}
		ResolveSessionUseCase session = unique(this.sessions);
		JdbcClient jdbc = unique(this.jdbcClients);
		JdbcTransactionManager transactionManager = unique(this.transactionManagers);
		HealthIndicator database = unique(this.databaseReadiness);
		SavedPlaceLibraryV2CatalogReadiness catalog = unique(this.catalogReadiness);
		if (session == null || jdbc == null || transactionManager == null
				|| database == null || catalog == null) {
			throw unavailable();
		}
		try {
			SavedPlaceLibraryCursorKeyring keyring = SavedPlaceLibraryCursorKeyring.parse(
					this.environment.getProperty("pinpop.saved-place-card-query.cursor.keys"),
					this.environment.getProperty(
							"pinpop.saved-place-card-query.cursor.active-kid"));
			if (!Status.UP.equals(database.health().getStatus()) || !catalog.isReady()) {
				throw unavailable();
			}
			register(graph(jdbc, transactionManager, keyring));
			this.runtimeState.activate(database, catalog);
		}
		catch (RuntimeException failure) {
			if ("saved-place library readiness failed".equals(failure.getMessage())) {
				throw failure;
			}
			throw unavailable();
		}
	}

	private static Graph graph(
			JdbcClient jdbc, JdbcTransactionManager transactionManager,
			SavedPlaceLibraryCursorKeyring keyring) {
		SavedPlaceLibraryCursorPort cursors =
				new AesGcmSavedPlaceLibraryCursorAdapter(keyring, Clock.systemUTC());
		SavedPlaceLibraryQueryRepository repository =
				new JdbcSavedPlaceLibraryQueryAdapter(jdbc);
		TransactionTemplate transactions = new TransactionTemplate(transactionManager);
		transactions.setReadOnly(true);
		transactions.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		transactions.setTimeout(2);
		SavedPlaceLibraryReadTransactionPort reads =
				new TransactionTemplateSavedPlaceLibraryReadTransaction(transactions);
		SavedPlaceLibraryQueryService useCase = new SavedPlaceLibraryQueryService(
				repository, cursors, reads, SavedPlaceLibraryQueryObservationPort.noop(),
				System::nanoTime);
		return new Graph(keyring, cursors, repository, reads, useCase);
	}

	private void register(Graph graph) {
		if (GRAPH_BEAN_NAMES.stream().anyMatch(this.beanFactory::containsBean)) {
			throw unavailable();
		}
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(0), graph.keyring());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(1), graph.cursors());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(2), graph.repository());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(3), graph.transactions());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(4), graph.useCase());
	}

	private static <T> T unique(ObjectProvider<T> provider) {
		try {
			return provider.getIfUnique();
		}
		catch (RuntimeException unavailable) {
			return null;
		}
	}

	private static IllegalStateException unavailable() {
		return new IllegalStateException("saved-place library readiness failed");
	}

	private record Graph(
			SavedPlaceLibraryCursorKeyring keyring,
			SavedPlaceLibraryCursorPort cursors,
			SavedPlaceLibraryQueryRepository repository,
			SavedPlaceLibraryReadTransactionPort transactions,
			SavedPlaceLibraryQueryService useCase) {
	}
}
