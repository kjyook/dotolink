package com.pinpop.placeenrichment.application.service.consumer;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import org.junit.jupiter.api.Test;

/** Consumer-layer and closed telemetry/privacy guard for the PP-183 source slice. */
class PlaceEnrichmentConsumerArchitectureTest {

	private static final String FEATURE = "com.pinpop.placeenrichment";

	private static final String APPLICATION = FEATURE + ".application.service.consumer";

	private static final String PORT_IN = FEATURE + ".application.port.in.consume";

	private static final String SUMMARY = FEATURE + ".domain.summary";

	private static final String WORKER = FEATURE + ".worker.consumer";

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(APPLICATION, PORT_IN, SUMMARY, WORKER);

	@Test
	void applicationAndSummaryRemainFrameworkVendorAndRawSourceIndependent() {
		noClasses()
			.that().resideInAnyPackage(APPLICATION + "..", PORT_IN + "..", SUMMARY + "..")
			.should().dependOnClassesThat().resideInAnyPackage(
					"org.springframework..", "com.rabbitmq..", "tools.jackson..",
					FEATURE + ".infrastructure..", FEATURE + ".worker..",
					"com.pinpop.extraction..", "com.pinpop.sourcecontext..",
					"com.pinpop.savedplacecard..", "org.slf4j..", "java.util.logging..")
			.check(PRODUCTION);
	}

	@Test
	void consumerApplicationAndWorkerUseOnlyApprovedLayerEdges() {
		noClasses()
			.that().resideInAnyPackage(APPLICATION + "..")
			.should().dependOnClassesThat().resideInAnyPackage(
					FEATURE + ".application.service.outbox..",
					FEATURE + ".application.service.scheduling..")
			.check(PRODUCTION);
		noClasses()
			.that().resideInAnyPackage(WORKER + "..")
			.should().dependOnClassesThat().resideInAnyPackage(
					FEATURE + ".application.service..",
					FEATURE + ".application.port.out..",
					FEATURE + ".domain..",
					FEATURE + ".infrastructure..",
					FEATURE + ".bootstrap..")
			.check(PRODUCTION);
	}

	@Test
	void everyTypedHoldReasonHasAnExactClosedObservationReason() {
		Set<String> observationReasons = Arrays.stream(
				ObservePlaceEnrichmentConsumerUseCase.Reason.values())
				.map(Enum::name).collect(Collectors.toUnmodifiableSet());
		assertThat(Arrays.stream(HoldReason.values()).map(Enum::name))
				.allMatch(observationReasons::contains);
		Set<String> aggregateReasons = Arrays.stream(PlaceEnrichmentObservation.Reason.values())
				.map(Enum::name).collect(Collectors.toUnmodifiableSet());
		assertThat(observationReasons).isSubsetOf(aggregateReasons.toArray(String[]::new));
	}
}
