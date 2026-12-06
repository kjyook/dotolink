package com.pinpop.modelinference.architecture.fixtures.registrationmetaresource.application.service;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.ImportResource;

@ComposedImportResourceRegistration.ComposedImportResource
public final class ComposedImportResourceRegistration {

	@Target(ElementType.TYPE)
	@Retention(RetentionPolicy.RUNTIME)
	@ImportResource("classpath:architecture-fixture.xml")
	@interface ComposedImportResource {
	}
}
