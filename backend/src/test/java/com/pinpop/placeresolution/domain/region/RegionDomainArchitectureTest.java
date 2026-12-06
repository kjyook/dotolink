package com.pinpop.placeresolution.domain.region;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** Executable JDK-only boundary for the PP-77 domain slice. */
class RegionDomainArchitectureTest {

	private static final String REGION_PACKAGE =
			"com.pinpop.placeresolution.domain.region";

	private static final JavaClasses REGION_CLASSES = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(REGION_PACKAGE);

	@Test
	void dependsOnlyOnTheJdkAndItsOwnDomainPackage() {
		String allowedType = "(?:\\[[ZBCSIJFD]|(?:\\[L)?(?:java\\..*|"
				+ REGION_PACKAGE.replace(".", "\\.") + "\\..*)(?:;)?)";
		assertThat(REGION_CLASSES)
				.flatMap(javaClass -> javaClass.getDirectDependenciesFromSelf())
				.allSatisfy(dependency -> assertThat(dependency.getTargetClass().getName())
						.matches(allowedType));
	}

	@Test
	void opensNoNetworkLoggingPersistenceFrameworkOrModelBoundary() {
		assertThat(REGION_CLASSES)
				.flatMap(javaClass -> javaClass.getDirectDependenciesFromSelf())
				.extracting(dependency -> dependency.getTargetClass().getName())
				.noneMatch(name -> name.startsWith("java.net.")
						|| name.startsWith("java.util.logging.")
						|| name.startsWith("org.springframework.")
						|| name.startsWith("jakarta.persistence.")
						|| name.startsWith("org.slf4j.")
						|| name.startsWith("com.pinpop.modelinference."));
	}
}
