package com.pinpop.placeresolution.api;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.pinpop.placeresolution.bootstrap.ModelInferenceCollectionContextBridge;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** Executable ADR 0005 and PP-79 inbound/composition boundary. */
class PlaceResolutionHttpArchitectureTest {

	private static final String FEATURE = "com.pinpop.placeresolution";

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(FEATURE);

	@Test
	void apiOnlyDependsOnItsPublicInputPortAndInboundFrameworks() {
		classes()
			.that().resideInAPackage(FEATURE + ".api..")
			.should().onlyDependOnClassesThat()
				.resideInAnyPackage(
						"java..",
						FEATURE + ".api..",
						FEATURE + ".application.port.in..",
						"com.pinpop.auth.application.port.in.session..",
						"com.pinpop.paidadmission.application.port.in..",
						"jakarta.servlet..",
						"org.springframework.beans.factory.annotation..",
						"org.springframework.http..",
						"org.springframework.security..",
						"org.springframework.stereotype..",
						"org.springframework.web..",
						"org.slf4j..",
						"tools.jackson..")
			.check(PRODUCTION);
	}

	@Test
	void forbiddenLayersHaveNoCrossFeatureImport() {
		noClasses()
			.that().resideInAnyPackage(
					FEATURE + ".api..",
					FEATURE + ".application.port.in..",
					FEATURE + ".application.port.out..",
					FEATURE + ".domain..",
					FEATURE + ".infrastructure..")
			.should().dependOnClassesThat()
				.resideInAnyPackage(
						"com.pinpop.extraction..",
						"com.pinpop.modelinference..")
			.check(PRODUCTION);
	}

	@Test
	void modelInferenceBridgeExistsOnlyInBootstrap() {
		assertThatPackage(ModelInferenceCollectionContextBridge.class, FEATURE + ".bootstrap");
	}

	private static void assertThatPackage(Class<?> type, String expected) {
		if (!type.getPackageName().equals(expected)) {
			throw new AssertionError(type.getName() + " must reside in " + expected);
		}
	}
}
