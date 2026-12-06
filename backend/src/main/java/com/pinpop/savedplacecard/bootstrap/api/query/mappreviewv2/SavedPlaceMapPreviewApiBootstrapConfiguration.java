package com.pinpop.savedplacecard.bootstrap.api.query.mappreviewv2;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewController;
import com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewOwnerResolver;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** Flagless route shell using the existing Auth principal as its only owner authority. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(SavedPlaceMapPreviewController.class)
public class SavedPlaceMapPreviewApiBootstrapConfiguration {

	@Bean
	SavedPlaceMapPreviewOwnerResolver savedPlaceMapPreviewOwnerResolver() {
		return authentication -> authentication != null
				&& authentication.getPrincipal() instanceof RequestPrincipal principal
						? principal.userId() : null;
	}
}
