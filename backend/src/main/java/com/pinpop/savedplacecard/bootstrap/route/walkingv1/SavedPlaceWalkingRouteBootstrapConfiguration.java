package com.pinpop.savedplacecard.bootstrap.route.walkingv1;

import java.util.Map;
import java.math.BigDecimal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.beans.factory.ObjectProvider;
import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteRequestContext;
import com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteRequestContextFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** API/no-profile composition; Worker never receives this route/provider graph. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SavedPlaceWalkingRouteBootstrapConfiguration {

	@Bean
    @ConditionalOnMissingBean(ProviderUsageObserver.class)
    ProviderUsageObserver savedplacecardProviderUsageObserver(ObjectProvider<ProviderTelemetry> telemetry) {
        ProviderTelemetry target=telemetry.getIfAvailable();
        if(target==null) return ProviderUsageObserver.noop();
        return ProviderUsageObserver.safe(new ProviderUsageObserver() {
            @Override public void activate(String operation,String model) { target.activate("kakao",operation,model); }
            @Override public Call open(String operation,String model) {
                ProviderTelemetry.Call call=target.open("kakao",operation,model);
                return new Call() {
                    @Override public void dispatched() { call.dispatched(); }
                    @Override public void result(String outcome) { call.result(outcome); }
                    @Override public void usage(Map<String,BigDecimal> units,boolean complete,String state,BigDecimal usd) {
                        call.usage(units,complete,state,usd);
                    }
                };
            }
        });
    }


	@Bean
	SavedPlaceWalkingRouteSettings savedPlaceWalkingRouteSettings(Environment environment) {
		return SavedPlaceWalkingRouteSettings.from(environment);
	}

	@Bean
	SavedPlaceWalkingRouteRuntimeState savedPlaceWalkingRouteRuntimeState(
			SavedPlaceWalkingRouteSettings settings) {
		return new SavedPlaceWalkingRouteRuntimeState(settings);
	}

	@Bean
	SavedPlaceWalkingRouteRequestContextFactory savedPlaceWalkingRouteRequestContextFactory(
			SavedPlaceWalkingRouteSettings settings) {
		return () -> new SavedPlaceWalkingRouteRequestContext(settings.deadline());
	}

	@Bean
	SavedPlaceWalkingRouteGraphActivator savedPlaceWalkingRouteGraphActivator(
			SavedPlaceWalkingRouteSettings settings,
			ObjectProvider<JdbcClient> jdbcClients,
			ObjectProvider<PlatformTransactionManager> transactions,
			ObjectProvider<ProviderConcurrencyCoordinator> concurrency,
			SavedPlaceWalkingRouteRuntimeState state,
			ConfigurableListableBeanFactory beanFactory) {
		return new SavedPlaceWalkingRouteGraphActivator(
				settings, jdbcClients, transactions, concurrency, state, beanFactory);
	}
}
