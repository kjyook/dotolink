package com.pinpop.modelinference.architecture.fixtures.registrationbean.application.service;

import org.springframework.context.annotation.Bean;

public class DirectBeanRegistration {

	@Bean
	String misplacedBean() {
		return "misplaced";
	}
}
