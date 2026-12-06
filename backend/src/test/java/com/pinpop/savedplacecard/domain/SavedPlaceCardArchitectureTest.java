package com.pinpop.savedplacecard.domain;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;

class SavedPlaceCardArchitectureTest {

	private static final JavaClasses FEATURE = new ClassFileImporter()
			.importPackages("com.pinpop.savedplacecard");

	@Test
	void domainAndApplicationRemainFrameworkAndJdbcIndependent() {
		noClasses()
				.that().resideInAnyPackage(
						"com.pinpop.savedplacecard.domain..",
						"com.pinpop.savedplacecard.application..")
				.and().doNotHaveSimpleName("SavedPlaceCardArchitectureTest")
				.should().dependOnClassesThat().resideInAnyPackage(
						"org.springframework..", "java.sql..", "javax.sql..")
				.check(FEATURE);
	}

	@Test
	void mapFirstPublicProjectionExposesOnlyJdkAndSameInboundTypes() {
		noClasses().that().haveNameMatching(
				"com\\.pinpop\\.savedplacecard\\.application\\.port\\.in\\.query\\.MapFirstSavedEnrichment(\\$.*)?")
				.should().dependOnClassesThat().resideOutsideOfPackages(
						"java..", "com.pinpop.savedplacecard.application.port.in.query..")
				.check(FEATURE);
	}

	@Test
	void infrastructureDoesNotSelfRegisterAndBootstrapOwnsFrameworkComposition() {
		for (Class<?> annotation : new Class<?>[] {
			Component.class, Repository.class, Configuration.class }) {
			noClasses()
					.that().resideInAPackage("com.pinpop.savedplacecard.infrastructure..")
					.should().beAnnotatedWith(
							annotation.asSubclass(java.lang.annotation.Annotation.class))
					.check(FEATURE);
		}
	}

	@Test
	void outboundAndInfrastructureDependenciesStayInsideTheirApprovedBoundaries() {
		noClasses()
				.that().resideInAPackage(
						"com.pinpop.savedplacecard.application.port.out..")
				.should().dependOnClassesThat().resideInAnyPackage(
						"com.pinpop.savedplacecard.application.port.in..",
						"com.pinpop.savedplacecard.application.service..")
				.check(FEATURE);
		noClasses()
				.that().resideInAPackage("com.pinpop.savedplacecard.infrastructure..")
				.should().dependOnClassesThat().resideInAnyPackage(
						"com.pinpop.savedplacecard.application.port.in..",
						"com.pinpop.savedplacecard.application.service..")
				.check(FEATURE);
	}
}
