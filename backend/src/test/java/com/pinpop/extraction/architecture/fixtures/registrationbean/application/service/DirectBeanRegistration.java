package com.pinpop.extraction.architecture.fixtures.registrationbean.application.service;

import org.springframework.context.annotation.Bean;

public final class DirectBeanRegistration {

	@Bean
	Object registeredBean() {
		return new Object();
	}
}
