package com.pinpop.placeenrichment.domain.mapfirst;

import static org.assertj.core.api.Assertions.*;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.pinpop.placeenrichment.application.port.out.MapFirstEnrichmentPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstModelPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstSourcePort;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

class MapFirstProfileTest {
	private static final String DOMAIN = "com.pinpop.placeenrichment.domain.mapfirst";
	private static final String SERVICE = "com.pinpop.placeenrichment.application.service.mapfirst";
	private static final String PORT = "com.pinpop.placeenrichment.application.port.out";
	private static final String NEUTRAL_DOMAIN = "com.pinpop.placeenrichment.domain.persistence";
	private static final String NEUTRAL_TYPES = DOMAIN.replace(".", "\\.") + "\\.(Naver.*|Neutral.*|PracticalParkingEvidence)";
	private static final String NEUTRAL_SERVICES = SERVICE.replace(".", "\\.")
			+ "\\.(NaverDirect.*|Naver(?:Joint|Minimal)EnrichmentService(?:\\$.*)?|SharedPhotoAcquisitionService)";
	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test void mainSchemaAcceptsSingletonButRejectsStructuralDamage() throws IOException {
		Schema schema = schema("candidate-output-schema-v1.json");
		var alternative = Map.of("value", "주차 불가", "sourceId", "s1", "quote", "주차 불가");
		var conflict = Map.of("field", "PARKING", "subject", "주차", "alternatives", List.of(alternative));
		assertThat(schema.validate(JSON.valueToTree(Map.of("facts", List.of(), "conflicts", List.of(conflict))))).isEmpty();
		assertThat(schema.validate(JSON.valueToTree(Map.of("facts", List.of(), "conflicts", List.of(
				Map.of("field", "PARKING", "subject", "주차", "alternatives", List.of())))))).isNotEmpty();
		assertThat(schema.validate(JSON.valueToTree(Map.of("facts", List.of(), "invented", true)))).isNotEmpty();
	}
	@Test void keywordByteLimitIsItemValidationNotWholeJsonDamage() throws IOException {
		Schema schema = schema("candidate-output-schema-v1.json");
		String good = "가".repeat(21) + "a", bad = good + "b";
		var quote = List.of(Map.of("sourceId", "s1", "quote", good));
		var wire = Map.of("facts", List.of(Map.of("field", "FEATURE_REVIEW", "value", good, "evidence", quote),
				Map.of("field", "FEATURE_REVIEW", "value", bad, "evidence", quote)));
		assertThat(schema.validate(JSON.valueToTree(wire))).isEmpty();
		assertThat(MapFirstCompletionPolicy.validKeyword(good)).isTrue();
		assertThat(MapFirstCompletionPolicy.validKeyword(bad)).isFalse();
	}
	@Test void promptRequestsSameInvocationDedupAndPreservesMapWebBoundaries() throws IOException {
		String map = resource("map-system-v1.txt"), web = resource("web-system-v1.txt");
		assertThat(map).contains("1..64 UTF-8 bytes", "Remove semantic duplicates within this same invocation",
				"kakao-map-review", "may support FEATURE_REVIEW only", "one retained block");
		assertThat(web).contains("1..64 UTF-8 bytes", "missingFields is empty", "generate keywords only",
				"There is no extra keyword-only refinement call", "whole-field locks");
		assertThat(resource("selection-system-v1.txt")).contains("zero to three", "unselected branch judgements are diagnostics",
				"성수역", "An absent branchName remains null");
		assertThat(schema("selection-output-schema-v1.json")).isNotNull();
	}
	@Test void coreUsesOnlyApprovedJdkDomainAndPortDependencies() {
		var main = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
				.importPackages(DOMAIN, SERVICE, PORT);
		// Keep the original Map-first core boundary; the neutral successor also uses W1's own domain values.
		classes().that().resideInAPackage(DOMAIN + "..").and().haveNameNotMatching(NEUTRAL_TYPES)
				.should().onlyDependOnClassesThat().resideInAnyPackage("java..", DOMAIN + "..").check(main);
		classes().that().resideInAPackage(DOMAIN + "..").and().haveNameMatching(NEUTRAL_TYPES)
				.should().onlyDependOnClassesThat().resideInAnyPackage("java..", DOMAIN + "..", NEUTRAL_DOMAIN + "..").check(main);
		classes().that().resideInAPackage(SERVICE + "..").and().haveNameNotMatching(NEUTRAL_SERVICES)
				.should().onlyDependOnClassesThat().resideInAnyPackage("java..", SERVICE + "..", PORT + "..", DOMAIN + "..").check(main);
		classes().that().resideInAPackage(SERVICE + "..").and().haveNameMatching(NEUTRAL_SERVICES)
				.should().onlyDependOnClassesThat().resideInAnyPackage("java..", SERVICE + "..", PORT + "..", DOMAIN + "..", NEUTRAL_DOMAIN + "..").check(main);
		classes().that().resideInAPackage(PORT).and().haveSimpleNameStartingWith("MapFirst")
				.should().onlyDependOnClassesThat().resideInAnyPackage("java..", PORT + "..", DOMAIN + "..").check(main);
	}
	@Test void componentScanCannotEnableTheNewPathOrAcquireCredentials() {
		try (var context = new AnnotationConfigApplicationContext()) {
			context.scan(SERVICE); context.refresh();
			assertThat(context.getBeansOfType(MapFirstEnrichmentPort.class)).isEmpty();
			assertThat(context.getBeansOfType(MapFirstSourcePort.class)).isEmpty();
			assertThat(context.getBeansOfType(MapFirstModelPort.class)).isEmpty();
		}
	}
	private static Schema schema(String name) throws IOException {
		return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
				builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources(false)))
				.getSchema(JSON.readTree(resource(name)));
	}
	private static String resource(String name) throws IOException {
		try (var stream = MapFirstProfileTest.class.getClassLoader().getResourceAsStream(MapFirstModelPort.RESOURCE_ROOT + name)) {
			if (stream == null) throw new IOException("missing versioned resource");
			return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
	}
}
