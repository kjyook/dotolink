package com.pinpop.extraction.architecture.fixtures.registrationapivalid.api;

import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

final class ApiInboundRegistrations {

	@Component
	@Profile("architecture-fixture")
	static final class HttpBindingHelper {
	}

	@RestController
	@Profile("architecture-fixture")
	static final class HttpController {
	}

	@RestControllerAdvice
	@Profile("architecture-fixture")
	static final class HttpControllerAdvice {
	}
}
