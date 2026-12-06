package com.pinpop.paidadmission.bootstrap;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService;
import com.pinpop.paidadmission.application.service.SyncExtractionAdmissionService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget;
import com.pinpop.paidadmission.infrastructure.persistence.TransactionalPaidProviderBudget;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@ApiRuntime
public class PaidAdmissionApiBootstrapConfiguration {
	@Bean PaidAdmissionPolicy paidAdmissionApiPolicy(Environment environment) {
		return PaidAdmissionProperties.from(environment);
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.paid-extraction.enabled", havingValue = "true")
	AuthSchemaRequirement paidAdmissionApiSchemaRequirement() {
		return new PaidAdmissionSchemaRequirement();
	}

	@Bean
	@ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class})
	@ConditionalOnProperty(name = "pinpop.paid-extraction.enabled", havingValue = "true")
	PaidProviderBudget paidAdmissionApiBudget(JdbcClient jdbc,
			JdbcTransactionManager transactionManager, PaidAdmissionPolicy policy) {
		TransactionTemplate transactions = new TransactionTemplate(transactionManager);
		transactions.setTimeout(3);
		return new TransactionalPaidProviderBudget(
				new JdbcPaidProviderBudget(jdbc, policy), transactions);
	}

    @Bean PaidProviderBudgetReservation recommendationEmbeddingBudget(ObjectProvider<PaidProviderBudget> budgets) {
        return new PaidProviderBudgetReservationService(vector->{
            var budget=budgets.getIfAvailable();if(budget==null)throw new IllegalStateException("Provider budget unavailable");
            return budget.reserve(vector);
        });
    }
	@Bean
	SyncExtractionAdmission syncExtractionAdmission(PaidAdmissionPolicy policy,
			ObjectProvider<PaidProviderBudget> budgets) {
		PaidProviderBudget budget = budgets.getIfAvailable();
		if (budget == null) return new SyncExtractionAdmissionService(policy);
		PaidProviderBudgetReservation reservations =
				new PaidProviderBudgetReservationService(budget);
		return new SyncExtractionAdmissionService(policy, reservations);
	}

	@Bean
	PaidAdmissionShutdownLifecycle paidAdmissionShutdownLifecycle(
			SyncExtractionAdmission admission) {
		return new PaidAdmissionShutdownLifecycle(admission);
	}
}
