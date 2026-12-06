package com.pinpop.savedplacecard.application.query.libraryv2;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryArchitectureTest {

	@Test
	void libraryV2DomainAndApplicationRemainFrameworkAndAdapterFree() {
		var classes = new ClassFileImporter().importPackages(
				"com.pinpop.savedplacecard.domain.query.libraryv2",
				"com.pinpop.savedplacecard.application.port.in.query.libraryv2",
				"com.pinpop.savedplacecard.application.port.out.query.libraryv2",
				"com.pinpop.savedplacecard.application.service.query.libraryv2");

		noClasses().that().resideInAnyPackage(
				"com.pinpop.savedplacecard.domain.query.libraryv2..",
				"com.pinpop.savedplacecard.application.port.in.query.libraryv2..",
				"com.pinpop.savedplacecard.application.port.out.query.libraryv2..",
				"com.pinpop.savedplacecard.application.service.query.libraryv2..")
				.should().dependOnClassesThat().resideInAnyPackage(
						"org.springframework..", "jakarta.servlet..", "java.sql..",
						"tools.jackson..", "com.fasterxml.jackson..", "io.micrometer..",
						"com.pinpop.auth..", "com.pinpop.savedplacecard.api..",
						"com.pinpop.savedplacecard.infrastructure..",
						"com.pinpop.savedplacecard.bootstrap..")
				.check(classes);
	}
}
