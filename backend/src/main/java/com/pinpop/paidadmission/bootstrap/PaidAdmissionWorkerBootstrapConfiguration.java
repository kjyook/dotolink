package com.pinpop.paidadmission.bootstrap;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

@WorkerRuntime
public class PaidAdmissionWorkerBootstrapConfiguration {
	@Bean PaidAdmissionPolicy paidAdmissionWorkerPolicy(Environment environment) {
		return PaidAdmissionProperties.from(environment);
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.paid-extraction.enabled", havingValue = "true")
	AuthSchemaRequirement paidAdmissionWorkerSchemaRequirement() {
		return new PaidAdmissionSchemaRequirement();
	}

	@Bean
	@ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class})
	@ConditionalOnProperty(name = "pinpop.paid-extraction.enabled", havingValue = "true")
	PaidProviderBudgetReservation paidAdmissionWorkerBudget(JdbcClient jdbc,
			JdbcTransactionManager transactionManager, PaidAdmissionPolicy policy) {
		PaidProviderBudget budget = new JdbcPaidProviderBudget(jdbc, policy);
		return new PaidProviderBudgetReservationService(budget);
	}
}
