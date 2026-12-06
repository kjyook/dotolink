package com.pinpop.placeresolution.application;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

/** Executable ADR 0005 and PP-78 dependency boundary. */
class PlaceResolutionApplicationArchitectureTest {

	private static final String FEATURE = "com.pinpop.placeresolution";

	private static final String PORT_IN = FEATURE + ".application.port.in";

	private static final String SERVICE = FEATURE + ".application.service";

	private static final JavaClasses APPLICATION = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(PORT_IN, SERVICE);

	@Test
	void publicInputPortUsesOnlyJdkAndSiblingPublicTypes() {
		classes()
				.that().resideInAPackage(PORT_IN + "..")
				.should().onlyDependOnClassesThat()
				.resideInAnyPackage("java..", PORT_IN + "..")
				.check(APPLICATION);
	}

	@Test
	void applicationServiceUsesOnlyApprovedOwnLayersAndCrossFeatureInputPorts() {
		classes()
				.that().resideInAPackage(SERVICE + "..")
				.should().onlyDependOnClassesThat(
                    com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage(
						"java..",
						"javax.crypto..",
						PORT_IN + "..",
						FEATURE + ".application.port.out..",
						FEATURE + ".domain..",
						SERVICE + "..",
						"com.pinpop.extraction.application.port.in..",
						"com.pinpop.modelinference.application.port.in..",
						"com.pinpop.providerconcurrency.application.port.in..",
                        "com.pinpop.paidadmission.application.port.in..",
                        "com.pinpop.placeidentity.application.port.in..")
                    .or(com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo(
                        com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.class))
                    .or(com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo(
                        com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.Binding.class)))
				.check(APPLICATION);
	}

	@Test
	void applicationHasNoFrameworkAdapterNetworkLoggingOrPersistenceDependency() {
		noClasses()
				.should().dependOnClassesThat()
				.resideInAnyPackage(
						"org.springframework..",
						"jakarta..",
						"tools.jackson..",
						"org.slf4j..",
						"java.util.logging..",
						FEATURE + ".api..",
						FEATURE + ".bootstrap..",
						FEATURE + ".infrastructure..")
				.check(APPLICATION);
	}

	@Test
	void proofBoundaryHasNoIoExecutorPersistenceOrTelemetryDependency() {
		noClasses()
				.that().resideInAPackage(SERVICE + ".proof..")
				.should().dependOnClassesThat()
				.resideInAnyPackage(
						"java.io..",
						"java.net.http..",
						"java.nio.file..",
						"java.sql..",
						"java.util.concurrent..",
						"java.util.logging..",
						"org.slf4j..",
						"io.micrometer..")
				.check(APPLICATION);
	}
}
