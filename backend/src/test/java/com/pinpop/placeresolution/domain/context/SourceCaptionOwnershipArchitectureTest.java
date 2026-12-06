package com.pinpop.placeresolution.domain.context;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class SourceCaptionOwnershipArchitectureTest {

	private final JavaClasses classes = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("com.pinpop.placeresolution");

	@Test
	void captionPolicyUsesOnlyJdkAndOwnDomainValues() {
		noClasses().that().resideInAPackage("..placeresolution.domain.context..")
				.should().dependOnClassesThat().resideOutsideOfPackages(
						"java..", "com.pinpop.placeresolution.domain..")
				.check(this.classes);
	}

	@Test
	void inboundWireValidationDoesNotImportDomainOrOutboundPolicy() {
		noClasses().that().resideInAPackage("..placeresolution.application.port.in..")
				.should().dependOnClassesThat().resideOutsideOfPackages(
						"java..", "com.pinpop.placeresolution.application.port.in..")
				.check(this.classes);
	}

	@Test
	void outboundCachePortHasNoValidatorOrPolicyFacade() {
		assertThat(this.classes.stream().filter(type ->
				type.getPackageName().startsWith("com.pinpop.placeresolution.application.port.out.contextcache")
						&& (type.getSimpleName().endsWith("Validator") || type.getSimpleName().endsWith("Policy"))))
				.isEmpty();
		noClasses().that().haveSimpleName("SourceContextSnapshotValidatorV2")
				.should().dependOnClassesThat().haveSimpleName("SourceContextCanonicalizer")
				.check(this.classes);
	}
}
