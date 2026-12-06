package com.pinpop.modelinference.architecture.fixtures.registrationmetaimport.application.service;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.Import;

@ComposedImportRegistration.ComposedImport
public final class ComposedImportRegistration {

	@Target(ElementType.TYPE)
	@Retention(RetentionPolicy.RUNTIME)
	@Import(ImportedType.class)
	@interface ComposedImport {
	}

	static final class ImportedType {
	}
}
