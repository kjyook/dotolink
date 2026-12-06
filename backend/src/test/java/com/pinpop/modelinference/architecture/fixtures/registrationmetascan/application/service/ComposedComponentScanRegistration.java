package com.pinpop.modelinference.architecture.fixtures.registrationmetascan.application.service;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.ComponentScan;

@ComposedComponentScanRegistration.ComposedScan
public final class ComposedComponentScanRegistration {

	@Target(ElementType.TYPE)
	@Retention(RetentionPolicy.RUNTIME)
	@ComponentScan("com.pinpop.example")
	@interface ComposedScan {
	}
}
