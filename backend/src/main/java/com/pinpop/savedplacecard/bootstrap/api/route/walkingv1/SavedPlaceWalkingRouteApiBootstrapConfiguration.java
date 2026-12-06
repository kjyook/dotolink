package com.pinpop.savedplacecard.bootstrap.api.route.walkingv1;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteAvailability;
import com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteController;
import com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteOwnerResolver;
import com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteRequestContextFactory;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteUseCase;
import com.pinpop.savedplacecard.bootstrap.route.walkingv1.SavedPlaceWalkingRouteSettings;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

/** Flagless authenticated route shell; runtime readiness remains behind the POST. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SavedPlaceWalkingRouteApiBootstrapConfiguration {

	@Bean
	SavedPlaceWalkingRouteOwnerResolver savedPlaceWalkingRouteOwnerResolver() {
		return authentication -> authentication != null
				&& authentication.getPrincipal() instanceof RequestPrincipal principal
						? principal.userId() : null;
	}

	@Bean
	SavedPlaceWalkingRouteController savedPlaceWalkingRouteController(
			ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases,
			SavedPlaceWalkingRouteOwnerResolver owners,
			SavedPlaceWalkingRouteAvailability availability,
			SavedPlaceWalkingRouteRequestContextFactory contexts,
			SavedPlaceWalkingRouteSettings settings) {
		return new SavedPlaceWalkingRouteController(
				useCases, owners, availability, contexts,
				settings.requestBodyMaxBytes(), settings.successBodyMaxBytes());
	}
}
