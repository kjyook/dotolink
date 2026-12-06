package com.pinpop.extractionjob.bootstrap;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

@ApiRuntime
class ExtractionJobApiDatabaseBootstrapConfiguration {
	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.enabled", havingValue = "true")
	AuthSchemaRequirement extractionJobApiSchemaRequirement(org.springframework.beans.factory.ObjectProvider<org.springframework.jdbc.core.simple.JdbcClient> jdbc) {
		return new ExtractionJobSchemaRequirement(jdbc::getIfAvailable);
	}
}
