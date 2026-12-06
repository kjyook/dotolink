package com.pinpop.savedplacecard.bootstrap.query;

import java.time.Clock;
import java.util.List;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservationPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardReadTransactionPort;
import com.pinpop.savedplacecard.application.service.query.SavedPlaceCardQueryService;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository;
import com.pinpop.savedplacecard.application.service.query.SavedPlaceCardDetailV2QueryService;
import com.pinpop.savedplacecard.infrastructure.query.HmacSavedPlaceCardCursorAdapter;
import com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardQueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV2QueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.MicrometerSavedPlaceCardQueryObservationAdapter;
import com.pinpop.savedplacecard.infrastructure.query.SavedPlaceCardCursorKeyring;

import io.micrometer.core.instrument.MeterRegistry;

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

/**
 * Registers the read graph only after normal singleton creation and configuration binding finish.
 * A failed startup readiness sample stays closed until the process is restarted or the capability
 * is rolled out again; it never leaves a partially registered query graph.
 */
final class SavedPlaceCardQueryGraphActivator implements SmartInitializingSingleton {

	private static final List<String> GRAPH_BEAN_NAMES = List.of(
			"savedPlaceCardCursorKeyring",
			"savedPlaceCardCursorPort",
			"savedPlaceCardQueryRepository",
			"savedPlaceCardQueryObservationPort",
			"savedPlaceCardQueryUseCases");
	private static final List<String> DETAIL_V2_BEAN_NAMES = List.of(
			"savedPlaceCardDetailV2QueryRepository",
			"savedPlaceCardDetailV2UseCase");

	private final Environment environment;

	private final JdbcClient jdbcClient;

	private final JdbcTransactionManager transactionManager;

	private final ObjectProvider<MeterRegistry> registries;

	private final HealthIndicator readiness;

	private final ConfigurableListableBeanFactory beanFactory;

	SavedPlaceCardQueryGraphActivator(
			Environment environment,
			JdbcClient jdbcClient,
			JdbcTransactionManager transactionManager,
			ObjectProvider<MeterRegistry> registries,
			HealthIndicator readiness,
			ConfigurableListableBeanFactory beanFactory) {
		this.environment = environment;
		this.jdbcClient = jdbcClient;
		this.transactionManager = transactionManager;
		this.registries = registries;
		this.readiness = readiness;
		this.beanFactory = beanFactory;
	}

	@Override
	public void afterSingletonsInstantiated() {
		boolean detailV2 = "true".equals(this.environment.getProperty(
				"pinpop.saved-place-card-detail-v2.enabled", "false"));
		Graph graph;
		try {
			if (!Status.UP.equals(this.readiness.health().getStatus())) {
				if (detailV2) {
					throw new IllegalStateException("saved-place detail v2 readiness failed");
				}
				return;
			}
			graph = buildGraph(detailV2);
		}
		catch (RuntimeException unavailable) {
			// Readiness and key parsing are intentionally fail-closed without leaking details.
			if (detailV2) {
				throw new IllegalStateException("saved-place detail v2 readiness failed");
			}
			return;
		}
		if (GRAPH_BEAN_NAMES.stream().anyMatch(this.beanFactory::containsBean)) {
			return;
		}
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(0), graph.keyring());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(1), graph.cursors());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(2), graph.repository());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(3), graph.observations());
		this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(4), graph.useCases());
		if (detailV2) {
			this.beanFactory.registerSingleton(
					DETAIL_V2_BEAN_NAMES.get(0), graph.detailV2Repository());
			this.beanFactory.registerSingleton(
					DETAIL_V2_BEAN_NAMES.get(1), graph.detailV2UseCase());

            if (graph.detailV3UseCase() != null) this.beanFactory.registerSingleton("savedPlaceCardDetailV3UseCase", graph.detailV3UseCase());
		}
	}

	private Graph buildGraph(boolean detailV2) {
		SavedPlaceCardCursorKeyring keyring = SavedPlaceCardCursorKeyring.parse(
				this.environment.getProperty("pinpop.saved-place-card-query.cursor.keys"),
				this.environment.getProperty(
						"pinpop.saved-place-card-query.cursor.active-kid"));
		SavedPlaceCardCursorPort cursors =
				new HmacSavedPlaceCardCursorAdapter(keyring, Clock.systemUTC());
		SavedPlaceCardQueryRepository repository =
				new JdbcSavedPlaceCardQueryAdapter(this.jdbcClient);
		MeterRegistry registry = this.registries.getIfAvailable();
		SavedPlaceCardQueryObservationPort observations = registry == null
				? SavedPlaceCardQueryObservationPort.noop()
				: new MicrometerSavedPlaceCardQueryObservationAdapter(registry);
		TransactionTemplate transactions = new TransactionTemplate(this.transactionManager);
		transactions.setReadOnly(true);
		transactions.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		transactions.setTimeout(2);
		SavedPlaceCardReadTransactionPort reads =
				new TransactionTemplateSavedPlaceCardReadTransaction(transactions);
		SavedPlaceCardQueryService useCases = new SavedPlaceCardQueryService(
				repository, cursors, observations, reads, System::nanoTime);
		SavedPlaceCardDetailV2QueryRepository detailV2Repository = detailV2
				? new JdbcSavedPlaceCardDetailV2QueryAdapter(this.jdbcClient, repository) : null;
		SavedPlaceCardDetailV2QueryService detailV2UseCase = detailV2
				? new SavedPlaceCardDetailV2QueryService(
						detailV2Repository, reads, observations, System::nanoTime) : null;
		return new Graph(keyring, cursors, repository, observations, useCases,
				detailV2Repository, detailV2UseCase, detailV2 &&
                detailV3SchemaAvailable()
                ? new com.pinpop.savedplacecard.application.service.query.SavedPlaceCardDetailV3QueryService(
                    new com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV3QueryAdapter(this.jdbcClient, detailV2Repository), reads) : null);
	}

    private boolean detailV3SchemaAvailable() {
        try { return com.pinpop.savedplacecard.infrastructure.persistence.JdbcSourceInformationRepository.schemaAvailable(this.jdbcClient); }
        catch (RuntimeException unavailable) { return false; } // A missing successor read graph must not disable the existing detail-v2 graph.
    }

	private record Graph(
			SavedPlaceCardCursorKeyring keyring,
			SavedPlaceCardCursorPort cursors,
			SavedPlaceCardQueryRepository repository,
			SavedPlaceCardQueryObservationPort observations,
			SavedPlaceCardQueryService useCases,
			SavedPlaceCardDetailV2QueryRepository detailV2Repository,
			SavedPlaceCardDetailV2QueryService detailV2UseCase,
            com.pinpop.savedplacecard.application.service.query.SavedPlaceCardDetailV3QueryService detailV3UseCase) {
	}
}
