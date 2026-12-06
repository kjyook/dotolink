package com.pinpop.auth.bootstrap.operations;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import org.junit.jupiter.api.Test;

/** Executable ADR 0005 boundary for PP-133 operations decorators and adapters. */
class AuthOperationsArchitectureTest {

	private static final String AUTH = "com.pinpop.auth";

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(AUTH);

	@Test
	void operationsDecoratorsAndRuntimeStateAreBootstrapOwned() {
		for (Class<?> type : List.of(
				AuthOperationsState.class,
				ObservedAuthMaintenance.class,
					ObservedAuthPiiRekey.class,
					ObservedUnlinkEventProcessor.class,
					ObservedWithdrawalRetry.class,
					ObservedAccountWithdrawal.class,
				ObservedUnlinkIngress.class,
				UnlinkEnvelopeObservationPostProcessor.class,
				AuthOperationsMetricsBinder.class)) {
			assertThat(type.getPackageName()).isEqualTo(AUTH + ".bootstrap.operations");
		}
		assertThat(PRODUCTION.stream()
				.map(type -> type.getPackageName())
				.noneMatch((AUTH + ".worker.operations")::equals)).isTrue();
	}

	@Test
	void observabilityInfrastructureDoesNotCallInboundOrRuntimeLayers() {
		noClasses()
			.that().resideInAPackage(AUTH + ".infrastructure.observability..")
			.should().dependOnClassesThat().resideInAnyPackage(
					AUTH + ".api..",
					AUTH + ".worker..",
					AUTH + ".application.port.in..",
					AUTH + ".application.service..",
					AUTH + ".bootstrap..")
			.check(PRODUCTION);
	}
}
