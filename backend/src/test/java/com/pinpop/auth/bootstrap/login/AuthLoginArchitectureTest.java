package com.pinpop.auth.bootstrap.login;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import org.junit.jupiter.api.Test;

class AuthLoginArchitectureTest {

	private static final JavaClasses AUTH = new ClassFileImporter()
		.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
		.importPackages("com.pinpop.auth");

	@Test
	void loginInboundPortsExposeOnlyJdkAndInboundPortTypes() {
		classes()
			.that().resideInAPackage("com.pinpop.auth.application.port.in.login..")
			.should().onlyDependOnClassesThat().resideInAnyPackage(
					"java..", "com.pinpop.auth.application.port.in..")
			.check(AUTH);
	}

	@Test
	void loginHttpBoundaryDoesNotDependOnDomainBootstrapOrOutboundAdapters() {
		classes()
			.that().resideInAPackage("com.pinpop.auth.api.login..")
			.should().onlyDependOnClassesThat().resideInAnyPackage(
					"java..", "jakarta.servlet..", "org.springframework..",
					"tools.jackson..", "com.pinpop.auth.api..",
					"com.pinpop.auth.application.port.in..")
			.check(AUTH);
	}

	@Test
	void kakaoLoginAdapterDoesNotDependOnInboundOrBootstrapPackages() {
		classes()
			.that().resideInAPackage("com.pinpop.auth.infrastructure.kakao.login..")
			.should().onlyDependOnClassesThat().resideInAnyPackage(
					"java..", "tools.jackson..",
					"com.pinpop.auth.application.port.out..",
					"com.pinpop.auth.domain..",
					"com.pinpop.auth.infrastructure.kakao.login..")
			.check(AUTH);
	}
}
