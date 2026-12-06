package com.pinpop.placeresolution.infrastructure.kakao;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** Fail-closed dependency and retention boundaries for the PP-76 slice. */
class PlaceResolutionKakaoArchitectureTest {

	private static final String FEATURE_PACKAGE = "com.pinpop.placeresolution";

	private static final String LOOKUP_PORT_PACKAGE =
			FEATURE_PACKAGE + ".application.port.out.lookup";

	private static final String KAKAO_PACKAGE = FEATURE_PACKAGE + ".infrastructure.kakao";

	private static final JavaClasses LOOKUP_CLASSES = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(LOOKUP_PORT_PACKAGE, KAKAO_PACKAGE);

	@Test
	void lookupSliceImportsNoOtherFeatureOrForbiddenLayer() {
		noClasses()
				.should().dependOnClassesThat()
				.resideInAnyPackage(
						"com.pinpop.modelinference..",
						"com.pinpop.extraction..",
						"com.pinpop.health..",
						"com.pinpop.worker..",
						FEATURE_PACKAGE + ".api..",
						FEATURE_PACKAGE + ".bootstrap..",
						FEATURE_PACKAGE + ".application.port.in..",
						FEATURE_PACKAGE + ".application.service..")
				.check(LOOKUP_CLASSES);
	}

	@Test
	void outboundPortIsFrameworkAdapterAndVendorIndependent() {
		noClasses()
				.that().resideInAPackage(LOOKUP_PORT_PACKAGE + "..")
				.should().dependOnClassesThat()
				.resideInAnyPackage(
						"org.springframework..",
						"jakarta..",
						"tools.jackson..",
						FEATURE_PACKAGE + ".infrastructure..")
				.check(LOOKUP_CLASSES);
	}

	@Test
	void adapterDoesNotSelfRegisterOrOpenLoggingPersistenceOrAnotherModelInput() {
		noClasses()
				.that().resideInAPackage(KAKAO_PACKAGE + "..")
				.should().dependOnClassesThat()
				.resideInAnyPackage(
						"org.springframework..",
						"jakarta.persistence..",
						"org.slf4j..",
						"java.util.logging..")
				.check(LOOKUP_CLASSES);
	}
}
