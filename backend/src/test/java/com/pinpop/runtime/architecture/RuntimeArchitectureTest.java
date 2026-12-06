package com.pinpop.runtime.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class RuntimeArchitectureTest {

	private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages("com.pinpop");

	@Test
	void productionRuntimeGraphIsFullyClassifiedAndExplicitlyRegistered() {
		assertThat(RuntimeArchitectureRules.violations(PRODUCTION_CLASSES)).isEmpty();
	}

	@Test
	void rejectsUnclassifiedOrMisplacedRuntimeComponents() {
		assertViolation("com.pinpop.runtimefixture.unclassified", "unclassified production configuration");
		assertViolation("com.pinpop.runtimefixture.misplaced", "outside bootstrap");
		assertViolation("com.pinpop.runtimefixture.api", "not explicitly registered by an API bootstrap");
		assertViolation("com.pinpop.runtimefixture.worker", "not explicitly registered by a Worker bootstrap");
		assertViolation("com.pinpop.runtimefixture.workermeta", "not explicitly registered by a Worker bootstrap");
		assertViolation("com.pinpop.runtimefixture.workerrepeatable",
				"not explicitly registered by a Worker bootstrap");
		assertViolation("com.pinpop.runtimefixture.controllerlocation", "controller outside api");
		assertViolation("com.pinpop.runtimefixture.workerlocation", "Worker inbound outside worker");
		assertViolation("com.pinpop.runtimefixture.dualrole", "both API and Worker runtime roles");
		assertViolation("com.pinpop.runtimefixture.runtimeimport", "non-approved runtime bootstrap type");
	}

	private static void assertViolation(String packageName, String expected) {
		JavaClasses fixtures = new ClassFileImporter().importPackages(packageName);
		List<String> violations = RuntimeArchitectureRules.violations(fixtures);
		assertThat(violations)
				.describedAs("fixture %s must fail closed", packageName)
				.anySatisfy(violation -> assertThat(violation).contains(expected));
	}
}
