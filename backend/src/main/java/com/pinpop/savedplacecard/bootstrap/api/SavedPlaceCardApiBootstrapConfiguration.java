package com.pinpop.savedplacecard.bootstrap.api;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.SavedPlaceCardBatchController;
import com.pinpop.savedplacecard.bootstrap.persistence.SavedPlaceCardPersistenceBootstrapConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotationMetadata;

/** Keeps the authenticated route present while composing writes only behind the kill switch. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import({
	SavedPlaceCardBatchController.class,
    com.pinpop.savedplacecard.api.MapPlaceSaveController.class,
    com.pinpop.savedplacecard.api.MixedPlaceCardBatchController.class,
    com.pinpop.savedplacecard.api.SourceInformationComparisonController.class,
	SavedPlaceCardApiBootstrapConfiguration.PersistenceImportSelector.class
})
public class SavedPlaceCardApiBootstrapConfiguration {

    @org.springframework.context.annotation.Bean
    com.pinpop.savedplacecard.api.MapPlaceSaveOwnerResolver mapPlaceSaveOwnerResolver(){
        return auth->auth!=null&&auth.getPrincipal() instanceof com.pinpop.auth.application.port.in.session.RequestPrincipal principal?principal.userId():null;
    }

	@ApiRuntime
	@ConditionalOnBean(ResolveSessionUseCase.class)
	@ConditionalOnProperty(
			name = {
				"pinpop.saved-place-card.enabled",
				"pinpop.auth.enabled",
				"pinpop.auth.serving-enabled"
			}, havingValue = "true")
	@Import(SavedPlaceCardPersistenceBootstrapConfiguration.class)
	static class EnabledPersistence {
	}

	/** Defers dependency conditions until the application's regular bean definitions exist. */
	static class PersistenceImportSelector implements DeferredImportSelector {

		@Override
		public String[] selectImports(AnnotationMetadata importingClassMetadata) {
			return new String[] { EnabledPersistence.class.getName() };
		}
	}
}
