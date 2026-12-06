package com.pinpop.extractionjob;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ExtractionJobArchitectureTest {

	private final JavaClasses classes = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("com.pinpop.extractionjob");

	@Test
	void workerAdaptersCallOnlyTheirPublicInboundApplicationBoundary() {
		noClasses().that().resideInAPackage("com.pinpop.extractionjob.worker..")
				.should().dependOnClassesThat().resideInAnyPackage(
						"com.pinpop.extractionjob.application.port.out..",
						"com.pinpop.extractionjob.application.service..",
						"com.pinpop.extractionjob.infrastructure..",
						"com.pinpop.extractionjob.bootstrap..")
				.check(this.classes);
	}
}
