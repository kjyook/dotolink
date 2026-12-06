package com.pinpop.modelinference.infrastructure.schema;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.pinpop.modelinference.application.port.out.ModelOutputSchemaValidator;
import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Enforces supplied response schemas with the pinned JSON Schema Draft 2020-12 dialect.
 *
 * <p>A schema is accepted only when it is one well-formed JSON object, declares no dialect other
 * than Draft 2020-12, references nothing outside its own document and validates against the
 * bundled meta-schema. Everything else is refused before a provider is contacted, so an
 * unenforceable schema can never be mistaken for a schema the model failed to satisfy.
 *
 * <p>Retrieval is closed in two independent ways: every reference must be a local fragment, and
 * the registry is built without remote fetching. Neither the schema nor the judged response is
 * logged or carried out of this class.
 */
public final class NetworkntModelOutputSchemaValidator implements ModelOutputSchemaValidator {

	private static final String DIALECT_ID = SpecificationVersion.DRAFT_2020_12.getDialectId();

	private static final List<String> REFERENCE_KEYWORDS =
			List.of("$ref", "$dynamicRef", "$recursiveRef");

	/** Keywords whose value is one subschema. {@code items} may also take the legacy array form. */
	private static final List<String> SUBSCHEMA_KEYWORDS = List.of(
			"additionalItems", "additionalProperties", "contains", "contentSchema", "else", "if",
			"items", "not", "propertyNames", "then", "unevaluatedItems", "unevaluatedProperties");

	/** Keywords whose value maps a name to a subschema. The names are data, not schemas. */
	private static final List<String> SUBSCHEMA_MAP_KEYWORDS = List.of(
			"$defs", "definitions", "dependentSchemas", "patternProperties", "properties");

	/** Keywords whose value is a list of subschemas. */
	private static final List<String> SUBSCHEMA_LIST_KEYWORDS =
			List.of("allOf", "anyOf", "oneOf", "prefixItems");

	/**
	 * The older keyword that a later draft split into {@code dependentSchemas} and
	 * {@code dependentRequired}. The pinned dialect still evaluates it, so it is a real schema
	 * position, but each value is either a subschema or a plain list of required property names.
	 */
	private static final String DEPENDENCIES_KEYWORD = "dependencies";

	/**
	 * A deployment enforces the few profiles it composes, so the cache exists to skip repeated
	 * compilation rather than to hold an open-ended set. Past the bound, later schemas are still
	 * enforced but compiled per call, which keeps caller-supplied text from growing this map.
	 */
	private static final int MAX_CACHED_SCHEMAS = 16;

	private final ObjectMapper documentMapper = JsonMapper.builder().build();

	private final Map<String, Optional<Schema>> compiled = new ConcurrentHashMap<>();

	private final SchemaRegistry registry;

	private final Schema metaSchema;

	public NetworkntModelOutputSchemaValidator() {
		this.registry = SchemaRegistry.withDefaultDialect(
				SpecificationVersion.DRAFT_2020_12,
				builder -> builder
					.schemaRegistryConfig(SchemaRegistryConfig.builder()
						/* Declared rather than inherited: types are compared exactly with no
						 * lenient coercion, formats assert instead of annotating, the walk stops
						 * at the first violation, and preloading initializes a compiled schema's
						 * validators eagerly so the cached instances stay safe to share. */
						.typeLoose(false)
						.formatAssertionsEnabled(true)
						.failFast(true)
						.preloadSchema(true)
						.build())
					.schemaLoader(loader -> loader.fetchRemoteResources(false)));
		this.metaSchema = this.registry.getSchema(SchemaLocation.of(DIALECT_ID));
	}

	@Override
	public boolean isEnforceable(String responseSchemaJson) {
		return schemaFor(responseSchemaJson).isPresent();
	}

	@Override
	public ModelOutputVerdict validate(String responseSchemaJson, String modelJson) {
		Optional<Schema> schema = schemaFor(responseSchemaJson);
		if (schema.isEmpty()) {
			return ModelOutputVerdict.SCHEMA_MISMATCH;
		}
		JsonNode output = parseSingleDocument(modelJson);
		if (output == null) {
			return ModelOutputVerdict.MALFORMED_JSON;
		}
		return conforms(schema.get(), output)
				? ModelOutputVerdict.CONFORMS
				: ModelOutputVerdict.SCHEMA_MISMATCH;
	}

	private Optional<Schema> schemaFor(String responseSchemaJson) {
		if (responseSchemaJson == null) {
			return Optional.empty();
		}
		Optional<Schema> cached = this.compiled.get(responseSchemaJson);
		if (cached != null) {
			return cached;
		}
		Optional<Schema> resolved = compile(responseSchemaJson);
		if (this.compiled.size() < MAX_CACHED_SCHEMAS) {
			this.compiled.putIfAbsent(responseSchemaJson, resolved);
		}
		return resolved;
	}

	private Optional<Schema> compile(String responseSchemaJson) {
		JsonNode schemaNode = parseSingleDocument(responseSchemaJson);
		if (schemaNode == null || !schemaNode.isObject()) {
			return Optional.empty();
		}
		if (!isEnforceableSchema(schemaNode)) {
			return Optional.empty();
		}
		try {
			if (!this.metaSchema.validate(schemaNode).isEmpty()) {
				return Optional.empty();
			}
			return Optional.of(this.registry.getSchema(schemaNode));
		}
		catch (RuntimeException exception) {
			// A schema the library refuses to compile or meta-validate is unenforceable.
			return Optional.empty();
		}
	}

	private boolean conforms(Schema schema, JsonNode output) {
		try {
			return schema.validate(output).isEmpty();
		}
		catch (RuntimeException exception) {
			// Fail-fast aborts the walk on the first violation, which is still a violation.
			return false;
		}
	}

	/**
	 * Walks the schema by its own structure rather than scanning every node, so a keyword is only
	 * read where a keyword can appear.
	 *
	 * <p>That distinction is the whole point: a member of {@code properties} names data, so a
	 * schema describing output that legitimately carries a {@code $ref} field is enforced instead
	 * of being mistaken for a reference. Literal values under {@code const}, {@code enum},
	 * {@code default} and {@code examples} are never entered for the same reason.
	 *
	 * <p>Two things are refused wherever they appear, not just at the root. A reference must be a
	 * same-document fragment, so nothing can reach another resource and no retrieval is attempted.
	 * A declared dialect must be the pinned one, so an embedded resource cannot smuggle in older
	 * semantics through a subschema that a local reference then reaches.
	 */
	private static boolean isEnforceableSchema(JsonNode node) {
		if (node.isBoolean()) {
			return true;
		}
		if (!node.isObject()) {
			return false;
		}
		JsonNode declaredDialect = node.get("$schema");
		if (declaredDialect != null && !isPinnedDialect(declaredDialect)) {
			return false;
		}
		for (String keyword : REFERENCE_KEYWORDS) {
			JsonNode reference = node.get(keyword);
			if (reference != null
					&& (!reference.isString() || !reference.stringValue().startsWith("#"))) {
				return false;
			}
		}
		for (String keyword : SUBSCHEMA_KEYWORDS) {
			JsonNode child = node.get(keyword);
			if (child != null && !isEnforceableSchemaOrList(child)) {
				return false;
			}
		}
		for (String keyword : SUBSCHEMA_MAP_KEYWORDS) {
			JsonNode child = node.get(keyword);
			if (child != null && !(child.isObject() && allEnforceable(child))) {
				return false;
			}
		}
		for (String keyword : SUBSCHEMA_LIST_KEYWORDS) {
			JsonNode child = node.get(keyword);
			if (child != null && !(child.isArray() && allEnforceable(child))) {
				return false;
			}
		}
		JsonNode dependencies = node.get(DEPENDENCIES_KEYWORD);
		return dependencies == null
				|| (dependencies.isObject() && allEnforceableDependency(dependencies));
	}

	/** A dependency is either a subschema or a required-name list, and only the former is walked. */
	private static boolean allEnforceableDependency(JsonNode dependencies) {
		for (JsonNode child : dependencies) {
			if (!child.isArray() && !isEnforceableSchema(child)) {
				return false;
			}
		}
		return true;
	}

	/** {@code items} predates the pinned dialect in the wild, so both forms are walked. */
	private static boolean isEnforceableSchemaOrList(JsonNode node) {
		return node.isArray() ? allEnforceable(node) : isEnforceableSchema(node);
	}

	private static boolean allEnforceable(JsonNode container) {
		for (JsonNode child : container) {
			if (!isEnforceableSchema(child)) {
				return false;
			}
		}
		return true;
	}

	/** An absent {@code $schema} takes the pinned default; any other declared dialect is refused. */
	private static boolean isPinnedDialect(JsonNode declared) {
		if (!declared.isString()) {
			return false;
		}
		String dialect = declared.stringValue();
		return DIALECT_ID.equals(dialect) || (DIALECT_ID + "#").equals(dialect);
	}

	/** Returns {@code null} when the text is not exactly one well-formed JSON document. */
	private JsonNode parseSingleDocument(String json) {
		if (json == null || json.isBlank()) {
			return null;
		}
		try (JsonParser parser = this.documentMapper.tokenStreamFactory().createParser(json)) {
			if (parser.nextToken() == null) {
				return null;
			}
			JsonNode root = this.documentMapper.readTree(parser);
			return parser.nextToken() == null ? root : null;
		}
		catch (JacksonException exception) {
			return null;
		}
	}
}
