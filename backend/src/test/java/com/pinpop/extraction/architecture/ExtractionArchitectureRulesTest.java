package com.pinpop.extraction.architecture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;

class ExtractionArchitectureRulesTest {

	private static final String FIXTURE_ROOT = "com.pinpop.extraction.architecture.fixtures";

	@Test
	void rejectsUnknownOrLegacyPackages() {
		assertRejected(
				ExtractionArchitectureRules.packageLayout(FIXTURE_ROOT + ".layout"),
				FIXTURE_ROOT + ".layout",
				"outside api, application ports/service, infrastructure or bootstrap");
	}

	@Test
	void rejectsApplicationRootProductionTypes() {
		assertRejected(
				ExtractionArchitectureRules.applicationRootIsEmpty(FIXTURE_ROOT + ".applicationroot"),
				FIXTURE_ROOT + ".applicationroot",
				"application-root production type");
	}

	@Test
	void rejectsProhibitedLayerEdges() {
		assertRejected(
				ExtractionArchitectureRules.dependencyEdges(FIXTURE_ROOT + ".edge"),
				FIXTURE_ROOT + ".edge",
				"violates API -> INFRASTRUCTURE");
	}

	@Test
	void rejectsProhibitedCrossFeatureEdges() {
		assertRejected(
				ExtractionArchitectureRules.dependencyEdges(FIXTURE_ROOT + ".crossfeature"),
				FIXTURE_ROOT + ".crossfeature",
				"prohibited cross-feature dependency");
	}

	@Test
	void allowsServiceToCallAnotherFeaturesPortIn() {
		String fixturePackage = FIXTURE_ROOT + ".crossfeatureallowed";
		JavaClasses fixtures = new ClassFileImporter().importPackages(fixturePackage);
		assertFalse(fixtures.isEmpty(), "positive fixture package must import at least one class");
		assertDoesNotThrow(() -> ExtractionArchitectureRules.dependencyEdges(fixturePackage).check(fixtures));
		assertDoesNotThrow(
				() -> ExtractionArchitectureRules.applicationIsFrameworkIndependent(fixturePackage).check(fixtures));
	}

	@Test
	void allowsOnlyTheApprovedRuntimeRoleAnnotationsFromBootstrap() {
		String allowedPackage = FIXTURE_ROOT + ".runtimeallowed";
		JavaClasses allowed = new ClassFileImporter().importPackages(allowedPackage);
		assertDoesNotThrow(
				() -> ExtractionArchitectureRules.dependencyEdges(allowedPackage).check(allowed));

		assertRejected(
				ExtractionArchitectureRules.dependencyEdges(FIXTURE_ROOT + ".runtimeinvalid"),
				FIXTURE_ROOT + ".runtimeinvalid",
				"prohibited cross-feature dependency");
	}

	@Test
	void rejectsLayerCycles() {
		assertRejected(
				ExtractionArchitectureRules.layerSlicesAreFreeOfCycles(FIXTURE_ROOT + ".cycle"),
				FIXTURE_ROOT + ".cycle",
				"Cycle detected");
	}

	@Test
	void rejectsFrameworkDependenciesFromApplication() {
		assertRejected(
				ExtractionArchitectureRules.applicationIsFrameworkIndependent(FIXTURE_ROOT + ".framework"),
				FIXTURE_ROOT + ".framework",
				"framework/provider/transport dependency");
	}

	@Test
	void rejectsFrameworkRegistrationOutsideApiAndBootstrap() {
		assertRejected(
				ExtractionArchitectureRules.frameworkRegistrationIsOwnedByApiOrBootstrap(
						FIXTURE_ROOT + ".registrationcomponent"),
				FIXTURE_ROOT + ".registrationcomponent",
				"self-registers outside approved api inbound/bootstrap ownership");
	}

	@Test
	void rejectsBeanMethodsOutsideBootstrapInIsolation() {
		assertRejected(
				ExtractionArchitectureRules.frameworkRegistrationIsOwnedByApiOrBootstrap(
						FIXTURE_ROOT + ".registrationbean"),
				FIXTURE_ROOT + ".registrationbean",
				"declares @Bean outside bootstrap");
	}

	@Test
	void rejectsDirectAndComposedImportsScansAndResourcesOutsideBootstrap() {
		for (String fixture : new String[] {
				"registrationimport",
				"registrationmetaimport",
				"registrationscan",
				"registrationmetascan",
				"registrationresource",
				"registrationmetaresource"
		}) {
			assertRejected(
					ExtractionArchitectureRules.frameworkRegistrationIsOwnedByApiOrBootstrap(
							FIXTURE_ROOT + "." + fixture),
					FIXTURE_ROOT + "." + fixture,
					"imports or scans framework configuration outside bootstrap");
		}
	}

	@Test
	void rejectsNonInboundApiStereotypes() {
		for (String fixture : new String[] {"configuration", "service", "repository"}) {
			assertRejected(
					ExtractionArchitectureRules.frameworkRegistrationIsOwnedByApiOrBootstrap(
							FIXTURE_ROOT + ".registrationapiinvalid." + fixture),
					FIXTURE_ROOT + ".registrationapiinvalid." + fixture,
					"self-registers outside approved api inbound/bootstrap ownership");
		}
	}

	@Test
	void rejectsProhibitedApiStereotypesEvenWhenCombinedWithAllowedAnnotations() {
		for (String fixture : new String[] {"componentservice", "controllerrepository"}) {
			assertRejected(
					ExtractionArchitectureRules.frameworkRegistrationIsOwnedByApiOrBootstrap(
							FIXTURE_ROOT + ".registrationapimixed." + fixture),
					FIXTURE_ROOT + ".registrationapimixed." + fixture,
					"self-registers outside approved api inbound/bootstrap ownership");
		}
	}

	@Test
	void allowsApiInboundRegistrations() {
		String fixturePackage = FIXTURE_ROOT + ".registrationapivalid";
		JavaClasses fixtures = new ClassFileImporter().importPackages(fixturePackage);
		assertFalse(fixtures.isEmpty(), "positive fixture package must import at least one class");
		assertDoesNotThrow(
				() -> ExtractionArchitectureRules.frameworkRegistrationIsOwnedByApiOrBootstrap(
						fixturePackage).check(fixtures));
	}

	@Test
	void rejectsObjectRegistrationSpisFromApi() {
		assertRejected(
				ExtractionArchitectureRules.frameworkRegistrationIsOwnedByApiOrBootstrap(
						FIXTURE_ROOT + ".registrationapi"),
				FIXTURE_ROOT + ".registrationapi",
				"uses a framework registration SPI outside bootstrap");
	}

	@Test
	void rejectsSelfRegisteringInfrastructureAdapters() {
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.stereotype"),
				FIXTURE_ROOT + ".selfregistration.stereotype",
				"self-registering infrastructure adapter");
	}

	@Test
	void rejectsComposedBeanMethodsInInfrastructure() {
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.metabean"),
				FIXTURE_ROOT + ".selfregistration.metabean",
				"registers an infrastructure bean");
	}

	@Test
	void rejectsRepeatedComponentScansInInfrastructure() {
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.repeatablescan"),
				FIXTURE_ROOT + ".selfregistration.repeatablescan",
				"self-registering infrastructure adapter");
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.metarepeatablescan"),
				FIXTURE_ROOT + ".selfregistration.metarepeatablescan",
				"self-registering infrastructure adapter");
	}

	@Test
	void rejectsInfrastructureRegistrationSpisWithoutAnnotations() {
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.applicationcontextinitializer"),
				FIXTURE_ROOT + ".selfregistration.applicationcontextinitializer",
				"ApplicationContextInitializerAdapter is a self-registering infrastructure adapter");
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.beanfactoryinitializer"),
				FIXTURE_ROOT + ".selfregistration.beanfactoryinitializer",
				"BeanFactoryInitializerAdapter is a self-registering infrastructure adapter");
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.beanregistrar"),
				FIXTURE_ROOT + ".selfregistration.beanregistrar",
				"BeanRegistrarAdapter is a self-registering infrastructure adapter");
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.beanfactorypostprocessor"),
				FIXTURE_ROOT + ".selfregistration.beanfactorypostprocessor",
				"BeanFactoryPostProcessorAdapter is a self-registering infrastructure adapter");
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.importregistrar"),
				FIXTURE_ROOT + ".selfregistration.importregistrar",
				"SpiRegisteredAdapter is a self-registering infrastructure adapter");
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.importselector"),
				FIXTURE_ROOT + ".selfregistration.importselector",
				"ImportSelectorAdapter is a self-registering infrastructure adapter");
		assertRejected(
				ExtractionArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.registryprocessor"),
				FIXTURE_ROOT + ".selfregistration.registryprocessor",
				"RegistryPostProcessorAdapter is a self-registering infrastructure adapter");
	}

	@Test
	void rejectsDisallowedPublicPortInSignatures() {
		assertRejected(
				ExtractionArchitectureRules.publicPortInSignaturesAreClosed(FIXTURE_ROOT + ".signature"),
				FIXTURE_ROOT + ".signature",
				"ExternalPayload");
	}

	private static void assertRejected(ArchRule rule, String fixturePackage, String expectedViolation) {
		JavaClasses fixtures = new ClassFileImporter().importPackages(fixturePackage);
		assertFalse(fixtures.isEmpty(), "negative fixture package must import at least one class");
		AssertionError error = assertThrows(AssertionError.class, () -> rule.check(fixtures));
		assertTrue(error.getMessage().contains(expectedViolation), error.getMessage());
	}
}
