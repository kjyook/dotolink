package com.pinpop.savedplacecard.bootstrap.query;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.SavedPlaceCardQuerySchemaRequirement;
import com.pinpop.savedplacecard.infrastructure.query.SavedPlaceCardCursorKeyring;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** Default-off API/no-profile composition for the HTTP-less saved-place read core. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(SavedPlaceCardQueryBootstrapConfiguration.QueryImportSelector.class)
public class SavedPlaceCardQueryBootstrapConfiguration {

	@ApiRuntime
	@Conditional(SafeQueryConfigurationCondition.class)
	@ConditionalOnBean(value = {
		JdbcClient.class,
		JdbcTransactionManager.class,
		ResolveSessionUseCase.class
	}, name = {
		"savedPlaceCardQuerySchemaRequirement",
		"postgresqlAuthHealthIndicator"
	})
	@Import(SavedPlaceCardQueryComposition.class)
	static class EnabledQuery {

		@Bean
		@ConditionalOnProperty(
				name = "pinpop.saved-place-card-detail-v2.enabled", havingValue = "true")
		AuthSchemaRequirement savedPlaceCardDetailV2SchemaRequirement() {
			return new SavedPlaceCardQuerySchemaRequirement.DetailV2();
		}
	}

	static final class SafeQueryConfigurationCondition implements Condition {

		@Override
		public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
			Environment environment = context.getEnvironment();
			String detailV2 = environment.getProperty(
					"pinpop.saved-place-card-detail-v2.enabled", "false");
			if (!("true".equals(detailV2) || "false".equals(detailV2))) {
				throw new IllegalArgumentException(
						"pinpop.saved-place-card-detail-v2.enabled must be exact lowercase true or false");
			}
			boolean prerequisites = "true".equals(environment.getProperty(
					"pinpop.saved-place-card-query.enabled", "false"))
					&& "true".equals(environment.getProperty("pinpop.auth.enabled", "false"))
					&& "true".equals(environment.getProperty(
							"pinpop.auth.serving-enabled", "false"));
			if ("true".equals(detailV2) && !prerequisites) {
				throw new IllegalArgumentException(
						"saved-place detail v2 requires query and serving auth");
			}
			if (!prerequisites) {
				return false;
			}
			try {
				SavedPlaceCardCursorKeyring.parse(
						environment.getProperty("pinpop.saved-place-card-query.cursor.keys"),
						environment.getProperty(
								"pinpop.saved-place-card-query.cursor.active-kid"));
				return true;
			}
			catch (IllegalArgumentException invalid) {
				if ("true".equals(detailV2)) {
					throw invalid;
				}
				return false;
			}
		}
	}

	static class QueryImportSelector implements DeferredImportSelector {

		@Override
		public String[] selectImports(AnnotationMetadata importingClassMetadata) {
			return new String[] { EnabledQuery.class.getName() };
		}
	}
}
