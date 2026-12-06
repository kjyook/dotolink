package com.pinpop.extractionjob.bootstrap;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

@WorkerRuntime
class ExtractionJobWorkerDatabaseBootstrapConfiguration {
	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.enabled", havingValue = "true")
	AuthSchemaRequirement extractionJobWorkerSchemaRequirement(org.springframework.beans.factory.ObjectProvider<org.springframework.jdbc.core.simple.JdbcClient> jdbc) {
		return new ExtractionJobSchemaRequirement(jdbc::getIfAvailable);
	}
}
