package com.pinpop.savedplacecard.application.query.mappreviewv2;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class SavedPlaceMapPreviewArchitectureTest {

	@Test
	void domainAndApplicationRemainFrameworkAndAdapterFree() {
		var classes = new ClassFileImporter()
				.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
				.importPackages(
				"com.pinpop.savedplacecard.domain.query.mappreviewv2",
				"com.pinpop.savedplacecard.application.port.in.query.mappreviewv2",
				"com.pinpop.savedplacecard.application.port.out.query.mappreviewv2",
				"com.pinpop.savedplacecard.application.service.query.mappreviewv2");

		noClasses().that().resideInAnyPackage(
				"com.pinpop.savedplacecard.domain.query.mappreviewv2..",
				"com.pinpop.savedplacecard.application.port.in.query.mappreviewv2..",
				"com.pinpop.savedplacecard.application.port.out.query.mappreviewv2..",
				"com.pinpop.savedplacecard.application.service.query.mappreviewv2..")
				.should().dependOnClassesThat().resideInAnyPackage(
						"org.springframework..", "jakarta.servlet..", "java.sql..",
						"tools.jackson..", "com.fasterxml.jackson..", "io.micrometer..",
						"com.pinpop.auth..", "com.pinpop.savedplacecard.api..",
						"com.pinpop.savedplacecard.infrastructure..",
						"com.pinpop.savedplacecard.bootstrap..")
				.check(classes);
	}

	@Test
	void mapPreviewProductionUsesAuthOnlyThroughItsApplicationInboundPort() {
		var classes = new ClassFileImporter()
				.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
				.importPackages(
						"com.pinpop.savedplacecard.api.query.mappreviewv2",
						"com.pinpop.savedplacecard.application.port.in.query.mappreviewv2",
						"com.pinpop.savedplacecard.application.port.out.query.mappreviewv2",
						"com.pinpop.savedplacecard.application.service.query.mappreviewv2",
						"com.pinpop.savedplacecard.bootstrap.api.query.mappreviewv2",
						"com.pinpop.savedplacecard.bootstrap.database.mappreviewv2",
						"com.pinpop.savedplacecard.bootstrap.query.mappreviewv2",
						"com.pinpop.savedplacecard.domain.query.mappreviewv2",
						"com.pinpop.savedplacecard.infrastructure.query.mappreviewv2");

		noClasses().should().dependOnClassesThat().resideInAnyPackage(
				"com.pinpop.auth.api..",
				"com.pinpop.auth.application.port.out..",
				"com.pinpop.auth.application.service..",
				"com.pinpop.auth.domain..",
				"com.pinpop.auth.infrastructure..",
				"com.pinpop.auth.bootstrap..")
				.check(classes);
	}
}
