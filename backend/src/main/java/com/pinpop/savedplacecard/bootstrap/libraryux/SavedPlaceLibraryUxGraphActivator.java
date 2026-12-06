package com.pinpop.savedplacecard.bootstrap.libraryux;

import java.time.Clock;
import java.util.List;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions;
import com.pinpop.savedplacecard.application.service.libraryux.SavedPlaceLibraryService;
import com.pinpop.savedplacecard.application.service.libraryux.ReadRecentVisitsService;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRecentVisitsRepository;
import com.pinpop.savedplacecard.infrastructure.libraryux.SavedPlaceLibraryCursorCodec;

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

/** Activates one API graph only after Auth, V9 catalog and keyring readiness. */
final class SavedPlaceLibraryUxGraphActivator implements SmartInitializingSingleton {
	private static final List<String> NAMES = List.of(
			"savedPlaceLibraryUxCursor", "savedPlaceLibraryUxRepository",
			"savedPlaceLibraryUxTransactions", "savedPlaceLibraryUxUseCase",
			"savedPlaceLibraryUxRecentVisitsRepository", "savedPlaceLibraryUxRecentVisitsUseCase");
	private final SavedPlaceLibraryUxSettings settings;
	private final AuthRuntimeSettings auth;
	private final Environment environment;
	private final ObjectProvider<ResolveSessionUseCase> sessions;
	private final ObjectProvider<JdbcClient> jdbc;
	private final ObjectProvider<JdbcTransactionManager> managers;
	private final ObjectProvider<HealthIndicator> database;
	private final ObjectProvider<SavedPlaceLibraryV9CatalogReadiness> catalog;
	private final SavedPlaceLibraryUxRuntimeState state;
	private final ConfigurableListableBeanFactory beans;

	SavedPlaceLibraryUxGraphActivator(SavedPlaceLibraryUxSettings settings,
			AuthRuntimeSettings auth, Environment environment,
			ObjectProvider<ResolveSessionUseCase> sessions, ObjectProvider<JdbcClient> jdbc,
			ObjectProvider<JdbcTransactionManager> managers,
			ObjectProvider<HealthIndicator> database,
			ObjectProvider<SavedPlaceLibraryV9CatalogReadiness> catalog,
			SavedPlaceLibraryUxRuntimeState state, ConfigurableListableBeanFactory beans) {
		this.settings = settings; this.auth = auth; this.environment = environment;
		this.sessions = sessions; this.jdbc = jdbc; this.managers = managers;
		this.database = database; this.catalog = catalog; this.state = state; this.beans = beans;
	}

	@Override
	public void afterSingletonsInstantiated() {
		if (!this.settings.enabled()) return;
		if (!this.auth.enabled() || unique(this.sessions) == null) throw unavailable();
		JdbcClient client = unique(this.jdbc);
		JdbcTransactionManager manager = unique(this.managers);
		HealthIndicator health = unique(this.database);
		SavedPlaceLibraryV9CatalogReadiness readiness = unique(this.catalog);
		if (client == null || manager == null || health == null || readiness == null
				|| !Status.UP.equals(health.health().getStatus()) || !readiness.isReady()) {
			throw unavailable();
		}
		try {
			SavedPlaceLibraryCursorPort cursor = new SavedPlaceLibraryCursorCodec(
					this.environment.getProperty("pinpop.saved-place-card-query.cursor.keys"),
					this.environment.getProperty("pinpop.saved-place-card-query.cursor.active-kid"),
					Clock.systemUTC());
			SavedPlaceLibraryRepository repository = new JdbcSavedPlaceLibraryRepository(client).withSharedReceiptCleanup((owner,card)->{var shared=beans.getBeanProvider(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.class).getIfAvailable();if(shared!=null)shared.removePrivateCardReceipts(owner,card);var intents=beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.class).getIfAvailable();if(intents!=null)intents.cancelPending(owner,card);});
			TransactionTemplate read = new TransactionTemplate(manager);
			read.setReadOnly(true);
			read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
			read.setTimeout(2);
			TransactionTemplate write = new TransactionTemplate(manager);
			write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
			write.setTimeout(3);
			SavedPlaceLibraryTransactions transactions =
					new TransactionTemplateSavedPlaceLibraryTransactions(read, write);
			SavedPlaceLibraryUseCase useCase = new SavedPlaceLibraryService(
					repository, cursor, transactions);
			var recentRepository = new JdbcRecentVisitsRepository(client);
			var recentUseCase = new ReadRecentVisitsService(
					recentRepository, transactions).withNeutralAccess(()->beans.getBeanProvider(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.class).getIfAvailable());
			register(cursor, repository, transactions, useCase, recentRepository, recentUseCase);
			this.state.activate(health, readiness);
		}
		catch (RuntimeException failure) { throw unavailable(); }
	}

	private void register(Object... values) {
		if (NAMES.stream().anyMatch(this.beans::containsBean)) throw unavailable();
		for (int index = 0; index < NAMES.size(); index++) {
			this.beans.registerSingleton(NAMES.get(index), values[index]);
		}
	}

	private static <T> T unique(ObjectProvider<T> provider) {
		try { return provider.getIfUnique(); }
		catch (RuntimeException unavailable) { return null; }
	}

	private static IllegalStateException unavailable() {
		return new IllegalStateException("saved-place library UX readiness failed");
	}
}
