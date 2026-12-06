package com.pinpop.savedplacecard.bootstrap.route.walkingv1;

import java.net.http.HttpClient;
import java.util.List;

import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationRepository;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteReadTransaction;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.WalkingDirectionsProvider;
import com.pinpop.savedplacecard.application.service.route.walkingv1.ProcessLocalWalkingRouteAdmission;
import com.pinpop.savedplacecard.application.service.route.walkingv1.SavedPlaceWalkingRouteService;
import com.pinpop.savedplacecard.infrastructure.route.walkingv1.JdbcSavedPlaceWalkingRouteDestinationAdapter;
import com.pinpop.savedplacecard.infrastructure.route.walkingv1.KakaoWalkingDirectionsAdapter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** Registers the provider graph only when every private runtime prerequisite is ready. */
final class SavedPlaceWalkingRouteGraphActivator implements SmartInitializingSingleton {

	private static final List<String> GRAPH_BEAN_NAMES = List.of(
			"savedPlaceWalkingRouteDestinationRepository",
			"savedPlaceWalkingRouteReadTransaction",
			"savedPlaceWalkingRouteAdmission",
			"savedPlaceWalkingDirectionsProvider",
			"findSavedPlaceWalkingRouteUseCase");

	private final SavedPlaceWalkingRouteSettings settings;
	private final ObjectProvider<JdbcClient> jdbcClients;
	private final ObjectProvider<PlatformTransactionManager> transactions;
	private final ObjectProvider<ProviderConcurrencyCoordinator> concurrency;
	private final SavedPlaceWalkingRouteRuntimeState state;
	private final ConfigurableListableBeanFactory beanFactory;

	SavedPlaceWalkingRouteGraphActivator(
			SavedPlaceWalkingRouteSettings settings,
			ObjectProvider<JdbcClient> jdbcClients,
			ObjectProvider<PlatformTransactionManager> transactions,
			ObjectProvider<ProviderConcurrencyCoordinator> concurrency,
			SavedPlaceWalkingRouteRuntimeState state,
			ConfigurableListableBeanFactory beanFactory) {
		this.settings = settings;
		this.jdbcClients = jdbcClients;
		this.transactions = transactions;
		this.concurrency = concurrency;
		this.state = state;
		this.beanFactory = beanFactory;
	}

	@Override
	public void afterSingletonsInstantiated() {
		if (!this.settings.ready()) return;
		JdbcClient jdbc = unique(this.jdbcClients);
		PlatformTransactionManager transactionManager = unique(this.transactions);
		ProviderConcurrencyCoordinator coordinator = unique(this.concurrency);
		if (jdbc == null || transactionManager == null || coordinator == null
				|| GRAPH_BEAN_NAMES.stream().anyMatch(this.beanFactory::containsBean)) {
			return;
		}
		try {
			SavedPlaceWalkingRouteDestinationRepository destinations =
					new JdbcSavedPlaceWalkingRouteDestinationAdapter(jdbc);
			SavedPlaceWalkingRouteReadTransaction readTransaction =
					new TransactionTemplateSavedPlaceWalkingRouteReadTransaction(
							transactionManager);
			ProcessLocalWalkingRouteAdmission admission =
					new ProcessLocalWalkingRouteAdmission(
							this.settings.principalHourlyLimit(),
							this.settings.principalActiveLimit(),
							this.settings.principalCapacity());
			WalkingDirectionsProvider provider = new KakaoWalkingDirectionsAdapter(
					HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
							.followRedirects(HttpClient.Redirect.NEVER).build(),
					this.settings.key(),
					this.settings.providerBodyMaxBytes(),
					this.settings.geometryCoordinateMax(),
					this.beanFactory.getBean(com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver.class));
			SavedPlaceWalkingRouteService useCase = new SavedPlaceWalkingRouteService(
					destinations, readTransaction, provider, admission, coordinator,
					this.settings.attribution(),()->this.beanFactory.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase.class).getIfAvailable());
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(0), destinations);
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(1), readTransaction);
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(2), admission);
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(3), provider);
			this.beanFactory.registerSingleton(GRAPH_BEAN_NAMES.get(4), useCase);
			this.state.activate();
		}
		catch (RuntimeException unavailable) {
			// Invalid private composition leaves the authenticated route shell closed at 503.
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
