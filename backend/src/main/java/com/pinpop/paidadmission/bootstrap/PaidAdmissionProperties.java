package com.pinpop.paidadmission.bootstrap;

import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import org.springframework.core.env.Environment;

final class PaidAdmissionProperties {
	private PaidAdmissionProperties() { }

	static PaidAdmissionPolicy from(Environment environment) {
		return new PaidAdmissionPolicy(
				flag(environment, "pinpop.paid-extraction.enabled"),
				environment.getProperty(
						"pinpop.paid-extraction.sync-user-hourly-limit", Integer.class, 10),
				environment.getProperty(
						"pinpop.paid-extraction.sync-user-active-limit", Integer.class, 1),
				environment.getProperty(
						"pinpop.paid-extraction.sync-user-capacity", Integer.class, 10_000),
				environment.getProperty(
						"pinpop.paid-extraction.budget.apify-hourly-limit", Integer.class, 100),
				environment.getProperty(
						"pinpop.paid-extraction.budget.gemini-hourly-limit", Integer.class, 100),
				environment.getProperty(
						"pinpop.paid-extraction.budget.kakao-hourly-limit", Integer.class, 1_000),
                environment.getProperty("pinpop.paid-extraction.budget.naver-local-hourly-limit", Integer.class, 0),
                environment.getProperty("pinpop.paid-extraction.budget.naver-geocode-hourly-limit", Integer.class, 0),
                environment.getProperty("pinpop.paid-extraction.budget.tavily-basic-credit-hourly-limit", Integer.class, 0));
	}

	private static boolean flag(Environment environment, String key) {
		String value = environment.getProperty(key, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(key + " must be exact lowercase true or false");
		}
		return Boolean.parseBoolean(value);
	}
}
