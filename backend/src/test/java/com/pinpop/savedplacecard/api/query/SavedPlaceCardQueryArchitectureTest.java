package com.pinpop.savedplacecard.api.query;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackages;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** Executable ADR 0005 boundary for the saved-place query inbound adapter. */
class SavedPlaceCardQueryArchitectureTest {

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages("com.pinpop.savedplacecard.api.query");

	@Test
	void apiHasNoCrossFeatureProductionDependency() {
		noClasses()
				.that().resideInAPackage("com.pinpop.savedplacecard.api.query..")
				.should().dependOnClassesThat(resideOutsideOfPackages(
						"java..",
						"com.pinpop.savedplacecard.api.query..",
						"com.pinpop.savedplacecard.application.port.in.query..",
						"jakarta.servlet..",
						"org.springframework.beans.factory..",
						"org.springframework.http..",
						"org.springframework.security.core..",
						"org.springframework.web.bind.annotation..",
						"tools.jackson..")
						.and(not(name("com.pinpop.savedplacecard.api.HttpOutcomeResponse")
								.or(name("com.pinpop.savedplacecard.application.port.in.HttpOutcome"))
								.or(name("com.pinpop.savedplacecard.application.port.in.HttpOutcome$Result")))))
				.check(PRODUCTION);
	}
}
