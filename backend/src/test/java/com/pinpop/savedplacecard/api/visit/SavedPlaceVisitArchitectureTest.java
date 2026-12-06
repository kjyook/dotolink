package com.pinpop.savedplacecard.api.visit;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import org.junit.jupiter.api.Test;

/** Executable PP-190/ADR 0005 boundary including the temporary auth deviation. */
class SavedPlaceVisitArchitectureTest {

	private static final Set<String> VISIT_BOOTSTRAP_AUTH_ALLOWLIST = Set.of(
			"com.pinpop.auth.bootstrap.security.AuthRuntimeSettings",
			"com.pinpop.auth.api.security.AuthProblemWriter",
			"com.pinpop.auth.api.security.AuthSecurityCookies",
			"com.pinpop.auth.api.security.AuthRequestSecurity",
			"com.pinpop.auth.api.security.AuthCookieWriter",
			"com.pinpop.auth.application.port.in.session.ResolveSessionUseCase",
			"com.pinpop.auth.application.port.in.session.RequestPrincipal",
			"com.pinpop.auth.application.port.in.session.AuthSessionException");

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages("com.pinpop");

	@Test
	void apiApplicationDomainAndInfrastructureNeverImportAuth() {
		noClasses()
				.that().resideInAnyPackage(
						"com.pinpop.savedplacecard.api.visit..",
						"com.pinpop.savedplacecard.application..visit..",
						"com.pinpop.savedplacecard.domain.visit..",
						"com.pinpop.savedplacecard.infrastructure.visit..")
				.should().dependOnClassesThat().resideInAPackage("com.pinpop.auth..")
				.check(PRODUCTION);
	}

	@Test
	void authNeverImportsVisitAndApiNeverOwnsTransactionsOrJdbc() {
		noClasses()
				.that().resideInAPackage("com.pinpop.auth..")
				.should().dependOnClassesThat().resideInAnyPackage(
						"com.pinpop.savedplacecard.api.visit..",
						"com.pinpop.savedplacecard.application..visit..",
						"com.pinpop.savedplacecard.domain.visit..",
						"com.pinpop.savedplacecard.infrastructure.visit..",
						"com.pinpop.savedplacecard.bootstrap.visit..")
				.check(PRODUCTION);
		noClasses()
				.that().resideInAPackage("com.pinpop.savedplacecard.api.visit..")
				.should().dependOnClassesThat().resideInAnyPackage(
						"java.sql..", "javax.sql..", "org.springframework.jdbc..",
						"org.springframework.transaction..",
						"com.pinpop.savedplacecard.infrastructure.visit..",
						"com.pinpop.savedplacecard.bootstrap.visit..")
				.check(PRODUCTION);
	}

	@Test
	void onlyTheExactAuthenticationFilterProjectsTheTransportPrincipal() {
		noClasses()
				.that().resideInAPackage("com.pinpop.savedplacecard.bootstrap.visit..")
				.and().doNotHaveSimpleName("SavedPlaceVisitAuthenticationFilter")
				.should().dependOnClassesThat().haveFullyQualifiedName(
						"com.pinpop.savedplacecard.api.visit.VisitRequestPrincipal")
				.check(PRODUCTION);
		noClasses()
				.that().haveSimpleName("SavedPlaceVisitAuthenticationFilter")
				.should().dependOnClassesThat().resideInAnyPackage(
						"com.pinpop.savedplacecard.application..visit..",
						"com.pinpop.savedplacecard.domain.visit..",
						"com.pinpop.savedplacecard.infrastructure.visit..")
				.check(PRODUCTION);
	}

	@Test
	void visitBootstrapUsesOnlyTheTemporaryExactAuthTypeAllowlist() {
		PRODUCTION.stream()
				.filter(type -> type.getPackageName().startsWith(
						"com.pinpop.savedplacecard.bootstrap.visit"))
				.flatMap(type -> type.getDirectDependenciesFromSelf().stream())
				.filter(dependency -> dependency.getTargetClass().getName()
						.startsWith("com.pinpop.auth."))
				.forEach(dependency -> {
					String target = dependency.getTargetClass().getName();
					assertThat(VISIT_BOOTSTRAP_AUTH_ALLOWLIST.stream().anyMatch(
							allowed -> target.equals(allowed)
									|| target.startsWith(allowed + "$")))
							.as("approved PP-190 Auth edge for %s", dependency)
							.isTrue();
				});
	}
}
