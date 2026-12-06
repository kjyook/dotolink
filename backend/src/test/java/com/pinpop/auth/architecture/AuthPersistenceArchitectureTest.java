package com.pinpop.auth.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;

class AuthPersistenceArchitectureTest {

	private static final JavaClasses AUTH = new ClassFileImporter()
		.importPackages("com.pinpop.auth");

	@Test
	void domainAndApplicationPortsRemainFrameworkAndJdbcIndependent() {
		noClasses()
			.that().resideInAnyPackage(
					"com.pinpop.auth.domain..", "com.pinpop.auth.application..")
			.should().dependOnClassesThat().resideInAnyPackage(
					"org.springframework..", "java.sql..", "javax.sql..")
			.check(AUTH);
	}

	@Test
	void infrastructureAdaptersDoNotSelfRegister() {
		for (Class<?> annotation : new Class<?>[] {
				Component.class, Repository.class, Configuration.class }) {
			noClasses()
				.that().resideInAPackage("com.pinpop.auth.infrastructure..")
				.should().beAnnotatedWith(annotation.asSubclass(java.lang.annotation.Annotation.class))
				.check(AUTH);
		}
	}
}
