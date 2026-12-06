package com.pinpop.modelinference.infrastructure.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import org.junit.jupiter.api.Test;

/**
 * The schemas here are deliberately unrelated to any consuming feature's vocabulary, which is
 * what proves the gate is generic rather than tailored to one caller's document shape.
 */
class NetworkntModelOutputSchemaValidatorTest {

	private static final String INVENTORY_SCHEMA = """
			{"type":"object","additionalProperties":false,"required":["sku","quantity"],\
			"properties":{"sku":{"type":"string"},"quantity":{"type":"integer","minimum":0}}}""";

	private static final String READING_SCHEMA = """
			{"$schema":"https://json-schema.org/draft/2020-12/schema",\
			"type":"array","items":{"type":"number"},"minItems":2}""";

	private final NetworkntModelOutputSchemaValidator validator =
			new NetworkntModelOutputSchemaValidator();

	@Test
	void enforcesUnrelatedSchemasIndependently() {
		assertThat(this.validator.isEnforceable(INVENTORY_SCHEMA)).isTrue();
		assertThat(this.validator.isEnforceable(READING_SCHEMA)).isTrue();

		assertThat(this.validator.validate(INVENTORY_SCHEMA, "{\"sku\":\"a-1\",\"quantity\":2}"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);
		assertThat(this.validator.validate(READING_SCHEMA, "[1,2.5]"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);

		assertThat(this.validator.validate(INVENTORY_SCHEMA, "[1,2.5]"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
		assertThat(this.validator.validate(READING_SCHEMA, "{\"sku\":\"a-1\",\"quantity\":2}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void reportsEveryKindOfSchemaViolationAsAMismatch() {
		assertThat(this.validator.validate(INVENTORY_SCHEMA, "{\"sku\":\"a-1\"}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
		assertThat(this.validator.validate(INVENTORY_SCHEMA, "{\"sku\":1,\"quantity\":2}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
		// A lenient type comparison would accept this; the gate compares types exactly.
		assertThat(this.validator.validate(INVENTORY_SCHEMA, "{\"sku\":\"a-1\",\"quantity\":\"2\"}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
		assertThat(this.validator.validate(INVENTORY_SCHEMA, "{\"sku\":\"a-1\",\"quantity\":-1}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
		assertThat(this.validator.validate(
				INVENTORY_SCHEMA, "{\"sku\":\"a-1\",\"quantity\":2,\"extra\":true}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void separatesOutputThatIsNotOneJsonDocumentFromOutputThatViolatesTheSchema() {
		assertThat(this.validator.validate(INVENTORY_SCHEMA, "{\"sku\":"))
			.isEqualTo(ModelOutputVerdict.MALFORMED_JSON);
		assertThat(this.validator.validate(INVENTORY_SCHEMA, "not json at all"))
			.isEqualTo(ModelOutputVerdict.MALFORMED_JSON);
		assertThat(this.validator.validate(INVENTORY_SCHEMA, ""))
			.isEqualTo(ModelOutputVerdict.MALFORMED_JSON);
		assertThat(this.validator.validate(INVENTORY_SCHEMA, "   "))
			.isEqualTo(ModelOutputVerdict.MALFORMED_JSON);
		assertThat(this.validator.validate(
				INVENTORY_SCHEMA, "{\"sku\":\"a-1\",\"quantity\":2}{\"sku\":\"a-2\",\"quantity\":3}"))
			.isEqualTo(ModelOutputVerdict.MALFORMED_JSON);
	}

	@Test
	void takesThePinnedDialectWhenTheSchemaDeclaresNoneAndRefusesAnyOtherDialect() {
		assertThat(this.validator.isEnforceable(INVENTORY_SCHEMA)).isTrue();
		assertThat(this.validator.isEnforceable(
				"{\"$schema\":\"https://json-schema.org/draft/2020-12/schema#\",\"type\":\"object\"}"))
			.isTrue();

		assertThat(this.validator.isEnforceable(
				"{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"type\":\"object\"}"))
			.isFalse();
		assertThat(this.validator.isEnforceable(
				"{\"$schema\":\"https://json-schema.org/draft/2019-09/schema\",\"type\":\"object\"}"))
			.isFalse();
		assertThat(this.validator.isEnforceable("{\"$schema\":7,\"type\":\"object\"}")).isFalse();
	}

	@Test
	void refusesASchemaThatIsNotOneJsonObjectOrViolatesTheMetaSchema() {
		assertThat(this.validator.isEnforceable(null)).isFalse();
		assertThat(this.validator.isEnforceable("")).isFalse();
		assertThat(this.validator.isEnforceable("{\"type\":")).isFalse();
		assertThat(this.validator.isEnforceable("[]")).isFalse();
		assertThat(this.validator.isEnforceable("true")).isFalse();
		assertThat(this.validator.isEnforceable("{} {}")).isFalse();
		assertThat(this.validator.isEnforceable("{\"type\":123}")).isFalse();
		assertThat(this.validator.isEnforceable("{\"required\":\"sku\"}")).isFalse();
	}

	@Test
	void refusesEveryReferenceThatWouldLeaveTheSchemaDocument() {
		assertThat(this.validator.isEnforceable("""
				{"type":"object","properties":{"a":{"$ref":\
				"https://json-schema.org/draft/2020-12/schema"}}}""")).isFalse();
		assertThat(this.validator.isEnforceable(
				"{\"type\":\"object\",\"properties\":{\"a\":{\"$ref\":\"other.json#/$defs/a\"}}}"))
			.isFalse();
		assertThat(this.validator.isEnforceable(
				"{\"type\":\"object\",\"properties\":{\"a\":{\"$dynamicRef\":\"https://x.test/s\"}}}"))
			.isFalse();
		assertThat(this.validator.isEnforceable(
				"{\"type\":\"object\",\"properties\":{\"a\":{\"$ref\":7}}}"))
			.isFalse();
	}

	/**
	 * Enumerated here independently of the validator so that a schema position the walk forgot
	 * fails this test rather than passing review. Each entry embeds one subschema at that
	 * keyword; the walk must reach it wherever it sits.
	 */
	private static final List<String> SCHEMA_BEARING_POSITIONS = List.of(
			"{\"additionalItems\":%s}",
			"{\"additionalProperties\":%s}",
			"{\"contains\":%s}",
			"{\"contentSchema\":%s}",
			"{\"else\":%s}",
			"{\"if\":%s}",
			"{\"items\":%s}",
			"{\"items\":[%s]}",
			"{\"not\":%s}",
			"{\"propertyNames\":%s}",
			"{\"then\":%s}",
			"{\"unevaluatedItems\":%s}",
			"{\"unevaluatedProperties\":%s}",
			"{\"$defs\":{\"a\":%s}}",
			"{\"definitions\":{\"a\":%s}}",
			"{\"dependencies\":{\"a\":%s}}",
			"{\"dependentSchemas\":{\"a\":%s}}",
			"{\"patternProperties\":{\"^a$\":%s}}",
			"{\"properties\":{\"a\":%s}}",
			"{\"allOf\":[%s]}",
			"{\"anyOf\":[%s]}",
			"{\"oneOf\":[%s]}",
			"{\"prefixItems\":[%s]}",
			"{\"properties\":{\"a\":{\"items\":{\"allOf\":[%s]}}}}");

	@Test
	void refusesAReferenceOutOfTheDocumentAtEverySchemaBearingKeyword() {
		String external = "{\"$ref\":\"https://schemas.invalid/x\"}";

		for (String position : SCHEMA_BEARING_POSITIONS) {
			assertThat(this.validator.isEnforceable(position.formatted(external)))
				.describedAs(position)
				.isFalse();
		}
	}

	@Test
	void refusesAForeignDialectAtEverySchemaBearingKeyword() {
		String foreign = """
				{"$id":"https://schemas.invalid/legacy",\
				"$schema":"http://json-schema.org/draft-07/schema#","type":"string"}""";

		for (String position : SCHEMA_BEARING_POSITIONS) {
			assertThat(this.validator.isEnforceable(position.formatted(foreign)))
				.describedAs(position)
				.isFalse();
		}
	}

	@Test
	void enforcesTheRequiredNameFormOfTheDependenciesKeyword() {
		String schema = "{\"type\":\"object\",\"dependencies\":{\"x\":[\"y\"]}}";

		assertThat(this.validator.isEnforceable(schema)).isTrue();
		assertThat(this.validator.validate(schema, "{\"x\":1,\"y\":2}"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);
		assertThat(this.validator.validate(schema, "{\"x\":1}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void enforcesASchemaWhoseDataCarriesAMemberNamedLikeAReferenceKeyword() {
		String schema = """
				{"type":"object","additionalProperties":false,\
				"properties":{"$ref":{"type":"string"},"$dynamicRef":{"type":"integer"}}}""";

		assertThat(this.validator.isEnforceable(schema)).isTrue();
		assertThat(this.validator.validate(schema, "{\"$ref\":\"a-1\",\"$dynamicRef\":2}"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);
		assertThat(this.validator.validate(schema, "{\"$ref\":2}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void readsNoKeywordOutOfALiteralValue() {
		String constSchema = """
				{"type":"object","properties":{"a":{"const":{"$ref":"https://schemas.invalid/x"}}}}""";
		String enumSchema = """
				{"type":"object","properties":{"a":{"enum":[{"$dynamicRef":"https://schemas.invalid/x"}]}}}""";

		assertThat(this.validator.isEnforceable(constSchema)).isTrue();
		assertThat(this.validator.isEnforceable(enumSchema)).isTrue();
		assertThat(this.validator.validate(
				constSchema, "{\"a\":{\"$ref\":\"https://schemas.invalid/x\"}}"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);
	}

	@Test
	void refusesAnEmbeddedResourceThatDeclaresAnotherDialect() {
		String schema = """
				{"type":"object","properties":{"a":{"$ref":"#/$defs/legacy"}},\
				"$defs":{"legacy":{"$id":"https://schemas.invalid/legacy",\
				"$schema":"http://json-schema.org/draft-07/schema#","type":"string"}}}""";

		assertThat(this.validator.isEnforceable(schema)).isFalse();
	}

	@Test
	void refusesADeclaredDialectAtEveryDepthNotOnlyTheRoot() {
		assertThat(this.validator.isEnforceable("""
				{"type":"object","properties":{"a":{\
				"$schema":"https://json-schema.org/draft/2019-09/schema","type":"string"}}}"""))
			.isFalse();
		assertThat(this.validator.isEnforceable("""
				{"type":"array","items":{"allOf":[{\
				"$schema":"http://json-schema.org/draft-07/schema#","type":"integer"}]}}"""))
			.isFalse();
	}

	@Test
	void refusesAReferenceThatLeavesTheDocumentAtEveryDepth() {
		assertThat(this.validator.isEnforceable("""
				{"type":"array","items":{"anyOf":[{"$ref":"https://schemas.invalid/x"}]}}"""))
			.isFalse();
		assertThat(this.validator.isEnforceable("""
				{"type":"object","$defs":{"a":{"$ref":"other.json#/$defs/a"}},\
				"properties":{"a":{"$ref":"#/$defs/a"}}}"""))
			.isFalse();
	}

	@Test
	void acceptsTheBooleanSubschemasThatOrdinarySchemasRelyOn() {
		String schema = """
				{"type":"object","additionalProperties":false,\
				"properties":{"a":{"type":"string"}},"unevaluatedProperties":false}""";

		assertThat(this.validator.isEnforceable(schema)).isTrue();
		assertThat(this.validator.validate(schema, "{\"a\":\"ok\"}"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);
		assertThat(this.validator.validate(schema, "{\"a\":\"ok\",\"b\":1}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void resolvesARemoteIdentifierLocallyInsteadOfRetrievingIt() {
		String schema = """
				{"$id":"https://schemas.invalid/inventory","type":"object",\
				"properties":{"a":{"$ref":"#/$defs/tag"}},"$defs":{"tag":{"type":"string"}}}""";

		assertThat(this.validator.isEnforceable(schema)).isTrue();
		assertThat(this.validator.validate(schema, "{\"a\":\"ok\"}"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);
		assertThat(this.validator.validate(schema, "{\"a\":1}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void enforcesASchemaWhoseReferencesStayInsideItsOwnDocument() {
		String schema = """
				{"type":"object","additionalProperties":false,"properties":{"a":{"$ref":"#/$defs/tag"}},\
				"$defs":{"tag":{"type":"string","minLength":2}}}""";

		assertThat(this.validator.isEnforceable(schema)).isTrue();
		assertThat(this.validator.validate(schema, "{\"a\":\"ok\"}"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);
		assertThat(this.validator.validate(schema, "{\"a\":\"x\"}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void assertsFormatsRatherThanAnnotatingThem() {
		String schema = "{\"type\":\"object\",\"properties\":{\"seenAt\":{\"type\":\"string\",\"format\":\"date\"}}}";

		assertThat(this.validator.validate(schema, "{\"seenAt\":\"2026-08-05\"}"))
			.isEqualTo(ModelOutputVerdict.CONFORMS);
		assertThat(this.validator.validate(schema, "{\"seenAt\":\"the fifth\"}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void judgesOutputAgainstAnUnenforceableSchemaAsAMismatchRatherThanThrowing() {
		assertThat(this.validator.validate("{\"$schema\":\"http://json-schema.org/draft-07/schema#\"}", "{}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
		assertThat(this.validator.validate("not a schema", "{}"))
			.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
	}

	@Test
	void judgesConcurrentRequestsAgainstOneCachedSchemaWithoutInterference() throws Exception {
		int workers = 8;
		ExecutorService executor = Executors.newFixedThreadPool(workers);
		try {
			List<Future<Boolean>> verdicts = executor.invokeAll(IntStream.range(0, workers)
				.<Callable<Boolean>>mapToObj(worker -> () -> {
					for (int round = 0; round < 50; round++) {
						boolean conforms = this.validator.validate(
								INVENTORY_SCHEMA, "{\"sku\":\"a-" + worker + "\",\"quantity\":" + round + "}")
								== ModelOutputVerdict.CONFORMS;
						boolean rejects = this.validator.validate(INVENTORY_SCHEMA, "{\"quantity\":1}")
								== ModelOutputVerdict.SCHEMA_MISMATCH;
						if (!conforms || !rejects) {
							return false;
						}
					}
					return true;
				})
				.toList());

			for (Future<Boolean> verdict : verdicts) {
				assertThat(verdict.get()).isTrue();
			}
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Test
	void keepsEnforcingSchemasBeyondTheCacheBound() {
		for (int index = 0; index < 40; index++) {
			String schema = "{\"type\":\"object\",\"required\":[\"f" + index + "\"]}";

			assertThat(this.validator.isEnforceable(schema)).isTrue();
			assertThat(this.validator.validate(schema, "{\"f" + index + "\":1}"))
				.isEqualTo(ModelOutputVerdict.CONFORMS);
			assertThat(this.validator.validate(schema, "{}"))
				.isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
		}
	}
}
