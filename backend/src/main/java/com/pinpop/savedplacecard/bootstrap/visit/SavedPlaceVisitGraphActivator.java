package com.pinpop.savedplacecard.bootstrap.visit;

import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitIdGenerator;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitMutationService;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitStateService;
import com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitCatalogReadiness;
import com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Activates the runtime graph only after exact auth/database/catalog startup readiness. */
final class SavedPlaceVisitGraphActivator implements SmartInitializingSingleton {

	private static final List<String> GRAPH_BEAN_NAMES = List.of(
			"savedPlaceVisitStore",
			"savedPlaceVisitTransactions",
			"savedPlaceVisitIdGenerator",
			"savedPlaceVisitMutationUseCases",
			"savedPlaceVisitStateUseCase");

	private final org.springframework.core.env.Environment environment;
    private final SavedPlaceVisitSettings settings;

	private final AuthRuntimeSettings auth;

	private final ObjectProvider<ResolveSessionUseCase> sessions;

	private final ObjectProvider<JdbcClient> jdbcClients;

	private final ObjectProvider<JdbcTransactionManager> transactionManagers;

	private final ObjectProvider<HealthIndicator> databaseReadiness;

	private final SavedPlaceVisitRuntimeState runtimeState;

	private final ConfigurableListableBeanFactory beanFactory;

	SavedPlaceVisitGraphActivator(
			SavedPlaceVisitSettings settings,
			AuthRuntimeSettings auth,
			ObjectProvider<ResolveSessionUseCase> sessions,
			ObjectProvider<JdbcClient> jdbcClients,
			ObjectProvider<JdbcTransactionManager> transactionManagers,
			ObjectProvider<HealthIndicator> databaseReadiness,
			SavedPlaceVisitRuntimeState runtimeState,
			ConfigurableListableBeanFactory beanFactory, org.springframework.core.env.Environment environment) {
		this.environment=environment;
        String flag=environment.getProperty("PINPOP_LOCATION_VISITS_ENABLED","false");
        if(!flag.equals("true")&&!flag.equals("false")) throw unavailable();
        this.settings = settings;
		this.auth = auth;
		this.sessions = sessions;
		this.jdbcClients = jdbcClients;
		this.transactionManagers = transactionManagers;
		this.databaseReadiness = databaseReadiness;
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
		ResolveSessionUseCase sessions = unique(this.sessions);
		JdbcClient jdbc = unique(this.jdbcClients);
		JdbcTransactionManager transactionManager = unique(this.transactionManagers);
		HealthIndicator readiness = unique(this.databaseReadiness);
		if (sessions == null || jdbc == null || transactionManager == null || readiness == null) {
			throw unavailable();
		}
		try {
			if (!Status.UP.equals(readiness.health().getStatus())
					|| !new SavedPlaceVisitCatalogReadiness(jdbc).isReady()) {
				throw unavailable();
			}
			register(graph(jdbc, transactionManager));
			this.runtimeState.activate(readiness);
		}
		catch (RuntimeException failure) {
			if (failure.getMessage() != null
					&& failure.getMessage().equals("saved-place visit readiness failed")) {
				throw failure;
			}
			throw unavailable();
		}
	}

	private Graph graph(JdbcClient jdbc, JdbcTransactionManager transactionManager) {
		SavedPlaceVisitStore store = new JdbcSavedPlaceVisitStore(jdbc);
		TransactionTemplate mutations = new TransactionTemplate(transactionManager);
		mutations.setReadOnly(false);
		mutations.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		mutations.setTimeout(3);
		TransactionTemplate reads = new TransactionTemplate(transactionManager);
		reads.setReadOnly(true);
		reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		reads.setTimeout(2);
		SavedPlaceVisitTransactionPort transactions =
				new TransactionTemplateSavedPlaceVisitTransactions(mutations, reads);
		SavedPlaceVisitIdGenerator ids = ignored -> UUID.randomUUID();
		SavedPlaceVisitMutationService mutationsUseCase =
				new SavedPlaceVisitMutationService(store, transactions, ids).withMyHomeActivities(
                    () -> beanFactory.getBeanProvider(com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.class).getIfAvailable());
		mutationsUseCase.withNeutralPlaces(()->beanFactory.getBeanProvider(com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.class).getIfAvailable());
        mutationsUseCase.withLocationStateReads(() -> new com.pinpop.savedplacecard.bootstrap.database.visitv2.MapPlaceVisitCatalogReadiness(jdbc).isReadReady());
        mutationsUseCase.withLocationWrites(() -> "true".equals(environment.getProperty("PINPOP_LOCATION_VISITS_ENABLED","false"))
            && runtimeState.available() && new com.pinpop.savedplacecard.bootstrap.database.visitv2.MapPlaceVisitCatalogReadiness(jdbc).isReady());
		SavedPlaceVisitStateService stateUseCase =
				new SavedPlaceVisitStateService(store, transactions).withNeutralPlaces(()->beanFactory.getBeanProvider(com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.class).getIfAvailable());
		return new Graph(store, transactions, ids, mutationsUseCase, stateUseCase);
	}

	private void register(Graph graph) {
		if (GRAPH_BEAN_NAMES.stream().anyMatch(this.beanFactory::containsBean)) {
			throw unavailable();
		}
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(0), graph.store());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(1), graph.transactions());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(2), graph.ids());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(3), graph.mutations());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(4), graph.state());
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
		return new IllegalStateException("saved-place visit readiness failed");
	}

	private record Graph(
			SavedPlaceVisitStore store,
			SavedPlaceVisitTransactionPort transactions,
			SavedPlaceVisitIdGenerator ids,
			SavedPlaceVisitMutationService mutations,
			SavedPlaceVisitStateService state) {
	}
}
