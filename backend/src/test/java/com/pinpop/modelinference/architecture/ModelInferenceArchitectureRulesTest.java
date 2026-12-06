package com.pinpop.modelinference.architecture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;

class ModelInferenceArchitectureRulesTest {

	private static final String FIXTURE_ROOT = "com.pinpop.modelinference.architecture.fixtures";

    @Test
    void observationBridgeIsAllowedOnlyFromBootstrapToOpsInboundPort() {
        String allowed = FIXTURE_ROOT + ".observationallowed";
        assertDoesNotThrow(() -> ModelInferenceArchitectureRules.dependencyEdges(allowed)
            .check(new ClassFileImporter().importPackages(allowed)));
        assertRejected(ModelInferenceArchitectureRules.dependencyEdges(FIXTURE_ROOT + ".observationinvalid"),
            FIXTURE_ROOT + ".observationinvalid", "prohibited cross-feature dependency");
    }

	@Test
	void rejectsApiDomainAndOtherUnknownPackages() {
		assertRejected(
				ModelInferenceArchitectureRules.packageLayout(FIXTURE_ROOT + ".layout"),
				FIXTURE_ROOT + ".layout",
				"MisplacedApiEndpoint is outside application ports/service, infrastructure or bootstrap");
		assertRejected(
				ModelInferenceArchitectureRules.packageLayout(FIXTURE_ROOT + ".layout"),
				FIXTURE_ROOT + ".layout",
				"MisplacedDomainValue is outside application ports/service, infrastructure or bootstrap");
	}

	@Test
	void rejectsApplicationRootProductionTypes() {
		assertRejected(
				ModelInferenceArchitectureRules.applicationRootIsEmpty(FIXTURE_ROOT + ".applicationroot"),
				FIXTURE_ROOT + ".applicationroot",
				"application-root production type");
	}

	@Test
	void rejectsProhibitedLayerEdges() {
		for (String violation : new String[] {
				"violates PORT_IN -> INFRASTRUCTURE",
				"violates PORT_OUT -> PORT_IN",
				"violates SERVICE -> BOOTSTRAP",
				"violates INFRASTRUCTURE -> PORT_IN"
		}) {
			assertRejected(
					ModelInferenceArchitectureRules.dependencyEdges(FIXTURE_ROOT + ".edge"),
					FIXTURE_ROOT + ".edge",
					violation);
		}
	}

	@Test
	void rejectsEveryCrossFeatureDependencyIncludingConsumerPortIn() {
		assertRejected(
				ModelInferenceArchitectureRules.dependencyEdges(FIXTURE_ROOT + ".crossfeature"),
				FIXTURE_ROOT + ".crossfeature",
				"prohibited cross-feature dependency");
	}

	@Test
	void allowsOnlyTheApprovedRuntimeRoleAnnotationsFromBootstrap() {
		String allowedPackage = FIXTURE_ROOT + ".runtimeallowed";
		JavaClasses allowed = new ClassFileImporter().importPackages(allowedPackage);
		assertDoesNotThrow(
				() -> ModelInferenceArchitectureRules.dependencyEdges(allowedPackage).check(allowed));

		assertRejected(
				ModelInferenceArchitectureRules.dependencyEdges(FIXTURE_ROOT + ".runtimeinvalid"),
				FIXTURE_ROOT + ".runtimeinvalid",
				"prohibited cross-feature dependency");
	}

	@Test
	void rejectsLayerCycles() {
		assertRejected(
				ModelInferenceArchitectureRules.layerSlicesAreFreeOfCycles(FIXTURE_ROOT + ".cycle"),
				FIXTURE_ROOT + ".cycle",
				"Cycle detected");
	}

	@Test
	void rejectsFrameworkDependenciesFromApplication() {
		assertRejected(
				ModelInferenceArchitectureRules.applicationIsFrameworkIndependent(FIXTURE_ROOT + ".framework"),
				FIXTURE_ROOT + ".framework",
				"framework/provider/transport dependency");
	}

	@Test
	void rejectsDirectAndMetaComponentRegistrationOutsideBootstrap() {
		for (String fixture : new String[] {"registrationcomponent", "registrationmetacomponent"}) {
			assertRejected(
					ModelInferenceArchitectureRules.frameworkRegistrationIsOwnedByBootstrap(
							FIXTURE_ROOT + "." + fixture),
					FIXTURE_ROOT + "." + fixture,
					"self-registers outside bootstrap ownership");
		}
	}

	@Test
	void rejectsBeanMethodsOutsideBootstrap() {
		assertRejected(
				ModelInferenceArchitectureRules.frameworkRegistrationIsOwnedByBootstrap(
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
					ModelInferenceArchitectureRules.frameworkRegistrationIsOwnedByBootstrap(
							FIXTURE_ROOT + "." + fixture),
					FIXTURE_ROOT + "." + fixture,
					"imports or scans framework configuration outside bootstrap");
		}
	}

	@Test
	void rejectsObjectRegistrationSpisFromApplication() {
		assertRejected(
				ModelInferenceArchitectureRules.frameworkRegistrationIsOwnedByBootstrap(
						FIXTURE_ROOT + ".registrationspi"),
				FIXTURE_ROOT + ".registrationspi",
				"uses a framework registration SPI outside bootstrap");
	}

	@Test
	void rejectsSelfRegisteringInfrastructureAdapters() {
		assertRejected(
				ModelInferenceArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.stereotype"),
				FIXTURE_ROOT + ".selfregistration.stereotype",
				"self-registering infrastructure adapter");
	}

	@Test
	void rejectsComposedBeanMethodsInInfrastructure() {
		assertRejected(
				ModelInferenceArchitectureRules.infrastructureDoesNotSelfRegister(
						FIXTURE_ROOT + ".selfregistration.metabean"),
				FIXTURE_ROOT + ".selfregistration.metabean",
				"registers an infrastructure bean");
	}

	@Test
	void rejectsRepeatedComponentScansInInfrastructure() {
		for (String fixture : new String[] {"repeatablescan", "metarepeatablescan"}) {
			assertRejected(
					ModelInferenceArchitectureRules.infrastructureDoesNotSelfRegister(
							FIXTURE_ROOT + ".selfregistration." + fixture),
					FIXTURE_ROOT + ".selfregistration." + fixture,
					"self-registering infrastructure adapter");
		}
	}

	@Test
	void rejectsInfrastructureRegistrationSpisWithoutAnnotations() {
		for (String[] fixture : new String[][] {
				{"applicationcontextinitializer", "ApplicationContextInitializerAdapter"},
				{"beanfactoryinitializer", "BeanFactoryInitializerAdapter"},
				{"beanregistrar", "BeanRegistrarAdapter"},
				{"beanfactorypostprocessor", "BeanFactoryPostProcessorAdapter"},
				{"importregistrar", "SpiRegisteredAdapter"},
				{"importselector", "ImportSelectorAdapter"},
				{"registryprocessor", "RegistryPostProcessorAdapter"}
		}) {
			assertRejected(
					ModelInferenceArchitectureRules.infrastructureDoesNotSelfRegister(
							FIXTURE_ROOT + ".selfregistration." + fixture[0]),
					FIXTURE_ROOT + ".selfregistration." + fixture[0],
					fixture[1] + " is a self-registering infrastructure adapter");
		}
	}

	@Test
	void rejectsDisallowedPublicPortInSignaturesOnMethodsConstructorsAndFields() {
		for (String leakingMember : new String[] {"InvalidPort", "LeakyConstructor", "LeakyField"}) {
			assertRejected(
					ModelInferenceArchitectureRules.publicPortInSignaturesAreClosed(
							FIXTURE_ROOT + ".signature"),
					FIXTURE_ROOT + ".signature",
					leakingMember);
		}
	}

	@Test
	void rejectsConsumerDomainVocabularyEvenWithoutACrossFeatureImport() {
		for (String restatedConcept : new String[] {"'place'", "'evidence'"}) {
			assertRejected(
					ModelInferenceArchitectureRules.carriesNoConsumerDomainVocabulary(
							FIXTURE_ROOT + ".vocabulary"),
					FIXTURE_ROOT + ".vocabulary",
					"declares the consumer domain concept " + restatedConcept);
		}
	}

	private static void assertRejected(ArchRule rule, String fixturePackage, String expectedViolation) {
		JavaClasses fixtures = new ClassFileImporter().importPackages(fixturePackage);
		assertFalse(fixtures.isEmpty(), "negative fixture package must import at least one class");
		AssertionError error = assertThrows(AssertionError.class, () -> rule.check(fixtures));
		assertTrue(error.getMessage().contains(expectedViolation), error.getMessage());
	}
}
