package com.pinpop.placeresolution.infrastructure.context;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/**
 * Fail-closed boundaries for the collection-context stage.
 *
 * <p>The rules read as prohibitions with nothing to point at, which is the intent: this work adds
 * no provider client, no cross-feature call and no region policy, and these rules are what keeps
 * a later change from adding one here instead of where it belongs.
 */
class PlaceResolutionContextArchitectureTest {

	private static final String FEATURE_PACKAGE = "com.pinpop.placeresolution";

	private static final String CONTEXT_PORT_PACKAGE =
			FEATURE_PACKAGE + ".application.port.out.context";

	private static final String CONTEXT_INFRASTRUCTURE_PACKAGE =
			FEATURE_PACKAGE + ".infrastructure.context";

	private static final JavaClasses CONTEXT_CLASSES = new ClassFileImporter()
				.withImportOption(new ImportOption.DoNotIncludeTests())
				.importPackages(CONTEXT_PORT_PACKAGE, CONTEXT_INFRASTRUCTURE_PACKAGE);

	/**
	 * The capability that runs this profile is reached from the composition root, never from
	 * here. Binding it in this package would put a cross-feature call where ADR 0005 forbids one.
	 */
	@Test
	void contextSliceImportsNoOtherFeatureIncludingTheModelInferenceCapability() {
		noClasses()
				.should().dependOnClassesThat()
				.resideInAnyPackage(
						"com.pinpop.modelinference..",
						"com.pinpop.extraction..",
						"com.pinpop.health..",
						"com.pinpop.worker..")
				.check(CONTEXT_CLASSES);
	}

	@Test
	void keepsTheOutboundPortFrameworkAndAdapterIndependent() {
		noClasses()
				.that().resideInAPackage(CONTEXT_PORT_PACKAGE + "..")
				.should().dependOnClassesThat()
				.resideInAnyPackage(
						"org.springframework..",
						"jakarta..",
						"tools.jackson..",
						FEATURE_PACKAGE + ".infrastructure..")
				.check(CONTEXT_CLASSES);
	}

	/** This stage reaches no network of its own; the capability owns every provider call. */
	@Test
	void contextSliceOpensNoTransportOfItsOwn() {
		noClasses()
				.should().dependOnClassesThat()
				.resideInAnyPackage("java.net..", "javax.net..", "java.nio.channels..")
				.check(CONTEXT_CLASSES);
	}

	/**
	 * The address-shape predicate reads nothing but the shared text rules, which is the executable
	 * form of its independence from region normalization: with no region vocabulary among its
	 * dependencies, no change to one can change what it recognises as an address.
	 */
	@Test
	void decidesAddressShapeWithoutAnyRegionPolicy() {
		JavaClass predicate = CONTEXT_CLASSES.get(AddressShapeV1.class);

		assertThat(predicate.getDirectDependenciesFromSelf())
			.extracting(dependency -> dependency.getTargetClass().getName())
			.allSatisfy(name -> assertThat(name).matches(
					"java\\..*|com\\.pinpop\\.placeresolution\\.application\\.port\\.out\\.context"
							+ "\\.ContextContract"));
	}
}
