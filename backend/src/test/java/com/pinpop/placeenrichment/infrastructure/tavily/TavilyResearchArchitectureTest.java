package com.pinpop.placeenrichment.infrastructure.tavily;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

/** Executable ADR 0005 and raw/private-data isolation for the PP-181 slice. */
class TavilyResearchArchitectureTest {

	private static final String FEATURE = "com.pinpop.placeenrichment";

	private static final String PORT = FEATURE + ".application.port.out.research";

	private static final String DOMAIN = FEATURE + ".domain.research";

	private static final String ADAPTER = FEATURE + ".infrastructure.tavily";

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(PORT, DOMAIN, ADAPTER);

	@Test
	void portAndDomainRemainFrameworkAndVendorIndependent() {
		noClasses()
			.that().resideInAnyPackage(PORT + "..", DOMAIN + "..")
			.should().dependOnClassesThat().resideInAnyPackage(
					"org.springframework..", "jakarta..", "tools.jackson..",
					FEATURE + ".infrastructure..")
			.check(PRODUCTION);
	}

	@Test
	void domainDoesNotDependOnTheApplicationLayer() {
		noClasses()
			.that().resideInAPackage(DOMAIN + "..")
			.should().dependOnClassesThat().resideInAPackage(FEATURE + ".application..")
			.check(PRODUCTION);
	}

	@Test
	void adapterDoesNotSelfRegisterLogPersistOrImportAnotherFeature() {
		noClasses()
			.that().resideInAPackage(ADAPTER + "..")
			.should().dependOnClassesThat().resideInAnyPackage(
					"org.springframework..", "jakarta.persistence..", "org.slf4j..",
					"java.util.logging..", "com.pinpop.auth..", "com.pinpop.extraction..",
					"com.pinpop.placeresolution..", "com.pinpop.savedplacecard..", "com.pinpop.opsobservability..")
			.check(PRODUCTION);
	}
}
