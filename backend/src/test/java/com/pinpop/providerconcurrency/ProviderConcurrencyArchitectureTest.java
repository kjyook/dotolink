package com.pinpop.providerconcurrency;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ProviderConcurrencyArchitectureTest {

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages("com.pinpop");

	@Test
	void packageLayoutIsClosed() {
		classes()
			.that().resideInAPackage("com.pinpop.providerconcurrency..")
			.should().resideInAnyPackage(
					"com.pinpop.providerconcurrency.application.port.in..",
					"com.pinpop.providerconcurrency.application.port.out..",
					"com.pinpop.providerconcurrency.application.service..",
					"com.pinpop.providerconcurrency.bootstrap..",
					"com.pinpop.providerconcurrency.infrastructure.observability..")
			.check(PRODUCTION);
	}

	@Test
	void featureConsumersUseOnlyTheInputPort() {
		noClasses()
			.that().resideInAnyPackage(
					"com.pinpop.extraction..",
					"com.pinpop.modelinference..",
					"com.pinpop.placeresolution..")
			.should().dependOnClassesThat().resideInAnyPackage(
					"com.pinpop.providerconcurrency.application.port.out..",
					"com.pinpop.providerconcurrency.application.service..",
					"com.pinpop.providerconcurrency.bootstrap..",
					"com.pinpop.providerconcurrency.infrastructure..")
			.check(PRODUCTION);
	}

	@Test
	void applicationServiceDoesNotImportTheObservabilityAdapter() {
		noClasses()
			.that().resideInAPackage(
					"com.pinpop.providerconcurrency.application.service..")
			.should().dependOnClassesThat().resideInAPackage(
					"com.pinpop.providerconcurrency.infrastructure..")
			.check(PRODUCTION);
	}
}
