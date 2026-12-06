package com.pinpop.placeresolution.livecalibration;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Closed, provider-free protocol parsed before any live adapter is initialized. */
final class LiveCalibrationProtocol {

	static final String PROTOCOL_VERSION =
			"pinpop.place-resolution-live-calibration-runner/v1";
	static final String MANIFEST_VERSION =
			"pinpop.place-resolution-live-calibration-manifest/v1";
	static final String REPORT_VERSION =
			"pinpop.place-resolution-live-calibration-report/v1";
	static final String BINDING_VERSION =
			"pinpop.place-resolution-live-calibration-execution-binding/v1";
	static final String LOCK_VERSION =
			"pinpop.place-resolution-live-calibration-lock/v1";
	static final String BUNDLE_VERSION =
			"pinpop.place-resolution-live-calibration-bundle/v1";

	static final int REQUEST_COUNT = 15;
	static final int CASE_COUNT = 5;
	static final int ROUND_COUNT = 3;
	static final int APIFY_CALL_CAP = 15;
	static final int GEMINI_CALL_CAP = 15;
	static final int KAKAO_CALL_CAP = 150;
	static final int KAKAO_CALLS_PER_REQUEST = 10;
	static final int MANIFEST_BYTE_CAP = 32 * 1024;

	private static final Pattern EXECUTION_ID =
			Pattern.compile("calibration-15-v[1-9][0-9]*");
	private static final Pattern FULL_SHA = Pattern.compile("[0-9a-f]{40}");
	private static final Pattern SHA_256 = Pattern.compile("sha256:[0-9a-f]{64}");
	private static final Pattern ACTOR_BUILD = Pattern.compile("[0-9]+[.][0-9]+[.][0-9]+");
	private static final Pattern CHARGE = Pattern.compile("0[.]0[1-5]");
	private static final Pattern NODE_VERSION = Pattern.compile("v[0-9]+[.][0-9]+[.][0-9]+");

	private static final List<String> BINDING_KEYS = List.of(
			"bindingVersion", "executionId", "specRef", "implementationRef",
			"protocolVersion", "bundleTreeSha256", "manifestSha256", "launcherSha256",
			"validatorNodeVersion", "validatorNodeBinarySha256", "javaRuntimeId",
			"javaBinarySha256", "providerConfigCanonicalTuple", "providerConfigSha256");

	private static final List<String> CONFIG_KEYS = List.of(
			"EXTRACTION_PROVIDERS_ENABLED", "APIFY_ENABLED", "APIFY_ACTOR_BUILD",
			"APIFY_MAX_TOTAL_CHARGE_USD", "MODEL_INFERENCE_ENABLED",
			"PLACE_RESOLUTION_ENABLED", "KAKAO_LOCAL_ENABLED");

	private static final List<String> RUNTIME_KEYS = List.of(
			"java.specification.version", "java.runtime.name", "java.runtime.version",
			"java.vendor", "java.vm.name", "os.arch");

	private static final ObjectMapper JSON = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
		.build();

	private LiveCalibrationProtocol() {
	}

	static Path selectTemporaryRoot() {
		HostFamily host = requireHostFamily();
		for (Path candidate : List.of(Path.of("/private/tmp"), Path.of("/tmp"))) {
			if (Files.isDirectory(candidate, NOFOLLOW_LINKS)
					&& !Files.isSymbolicLink(candidate)) {
				statValue(host, "inode", candidate);
				return candidate;
			}
		}
		throw new ProtocolFailure("temporary root unavailable");
	}

	static Path runtimeRoot(String executionId) {
		requireExecutionId(executionId);
		return selectTemporaryRoot().resolve("pinpop-live-calibration").resolve(executionId);
	}

	static String statValue(String semanticKey, Path path) {
		return statValue(requireHostFamily(), semanticKey, path);
	}

	static void requireExecutionId(String executionId) {
		if (executionId == null || !EXECUTION_ID.matcher(executionId).matches()) {
			throw new ProtocolFailure("execution id mismatch");
		}
	}

	static String canonicalRecordPath(String executionId) {
		requireExecutionId(executionId);
		return "docs/executions/place-resolution-live-provider-timing-calibration/"
				+ executionId + ".md";
	}

	private static HostFamily requireHostFamily() {
		Path uname = Path.of("/usr/bin/uname");
		Path stat = Path.of("/usr/bin/stat");
		requireSystemExecutable(uname);
		requireSystemExecutable(stat);
		return switch (systemOutput(List.of(uname.toString(), "-s"), 16)) {
			case "Darwin" -> HostFamily.DARWIN;
			case "Linux" -> HostFamily.LINUX;
			default -> throw new ProtocolFailure("unsupported host");
		};
	}

	private static String statValue(HostFamily host, String semanticKey, Path path) {
		String format = switch (semanticKey) {
			case "mode" -> host == HostFamily.DARWIN ? "%Lp" : "%a";
			case "uid" -> "%u";
			case "nlink" -> host == HostFamily.DARWIN ? "%l" : "%h";
			case "inode" -> "%i";
			case "size" -> host == HostFamily.DARWIN ? "%z" : "%s";
			default -> throw new ProtocolFailure("unknown filesystem semantic");
		};
		String flag = host == HostFamily.DARWIN ? "-f" : "-c";
		String value = systemOutput(
				List.of("/usr/bin/stat", flag, format, path.toString()), 64);
		if (!value.matches("[0-9]+")) {
			throw new ProtocolFailure("filesystem metadata mismatch");
		}
		return value;
	}

	private static void requireSystemExecutable(Path path) {
		if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.isSymbolicLink(path)
				|| !Files.isExecutable(path)) {
			throw new ProtocolFailure("system tool unavailable");
		}
	}

	private static String systemOutput(List<String> command, int byteCap) {
		try {
			ProcessBuilder builder = new ProcessBuilder(command);
			Map<String, String> environment = builder.environment();
			environment.clear();
			environment.put("PATH", "/usr/bin:/bin");
			environment.put("LC_ALL", "C");
			Process process = builder.start();
			byte[] stdout = process.getInputStream().readNBytes(byteCap + 1);
			byte[] stderr = process.getErrorStream().readNBytes(byteCap + 1);
			if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
					|| process.exitValue() != 0 || stdout.length > byteCap
					|| stderr.length != 0) {
				process.destroyForcibly();
				throw new ProtocolFailure("system tool failed");
			}
			return new String(stdout, StandardCharsets.UTF_8).strip();
		}
		catch (IOException exception) {
			throw new ProtocolFailure("system tool failed");
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new ProtocolFailure("system tool failed");
		}
	}

	private enum HostFamily {
		DARWIN,
		LINUX
	}

	static Manifest parseManifest(
			byte[] bytes,
			String expectedExecutionId,
			String expectedSha256,
			NormalizeInstagramUrlUseCase normalizer) {
		Objects.requireNonNull(bytes, "bytes");
		Objects.requireNonNull(normalizer, "normalizer");
		requireExecutionId(expectedExecutionId);
		if (bytes.length == 0 || bytes.length > MANIFEST_BYTE_CAP
				|| !sha256(bytes).equals(expectedSha256)) {
			throw new ProtocolFailure("manifest binding mismatch");
		}
		JsonNode root = parseSingle(bytes);
		requireObjectKeys(root, List.of("schemaVersion", "executionId", "cases"));
		if (!MANIFEST_VERSION.equals(requiredText(root, "schemaVersion"))
				|| !expectedExecutionId.equals(requiredText(root, "executionId"))) {
			throw new ProtocolFailure("manifest identity mismatch");
		}
		JsonNode casesNode = root.get("cases");
		if (casesNode == null || !casesNode.isArray() || casesNode.size() != CASE_COUNT) {
			throw new ProtocolFailure("manifest case count mismatch");
		}
		List<ManifestCase> cases = new ArrayList<>(CASE_COUNT);
		Set<NormalizedInstagramUrl> normalizedTargets = new LinkedHashSet<>();
		for (int index = 0; index < CASE_COUNT; index++) {
			JsonNode candidate = casesNode.get(index);
			requireObjectKeys(candidate, List.of("caseId", "url"));
			String expectedCaseId = "case%02d".formatted(index + 1);
			if (!expectedCaseId.equals(requiredText(candidate, "caseId"))) {
				throw new ProtocolFailure("manifest case order mismatch");
			}
			String url = requiredText(candidate, "url");
			NormalizeInstagramUrlUseCase.Result result = normalizer.normalize(url);
			if (!(result instanceof NormalizeInstagramUrlUseCase.Accepted accepted)
					|| !accepted.target().normalizedUrl().equals(url)
					|| !normalizedTargets.add(accepted.target())) {
				throw new ProtocolFailure("manifest URL is not a unique canonical direct target");
			}
			cases.add(new ManifestCase(expectedCaseId, url, accepted.target()));
		}
		return new Manifest(expectedExecutionId, List.copyOf(cases), expectedSha256, bytes.clone());
	}

	static ExecutionBinding parseBinding(String recordText, String expectedExecutionId) {
		Objects.requireNonNull(recordText, "recordText");
		requireExecutionId(expectedExecutionId);
		List<String> blocks = preconditionTextBlocks(recordText);
		if (blocks.size() != 1) {
			throw new ProtocolFailure("execution binding block count mismatch");
		}
		String exactBytes = blocks.getFirst();
		Map<String, String> fields = parseOrderedFields(exactBytes, BINDING_KEYS);
		if (!BINDING_VERSION.equals(fields.get("bindingVersion"))
				|| !expectedExecutionId.equals(fields.get("executionId"))
				|| !PROTOCOL_VERSION.equals(fields.get("protocolVersion"))) {
			throw new ProtocolFailure("execution binding identity mismatch");
		}
		requireMatch(fields.get("specRef"), FULL_SHA, "spec ref");
		requireMatch(fields.get("implementationRef"), FULL_SHA, "implementation ref");
		for (String field : List.of(
				"bundleTreeSha256", "manifestSha256", "launcherSha256",
				"validatorNodeBinarySha256", "javaBinarySha256", "providerConfigSha256")) {
			requireMatch(fields.get(field), SHA_256, field);
		}
		requireMatch(fields.get("validatorNodeVersion"), NODE_VERSION, "Node version");

		ProviderConfig providerConfig = ProviderConfig.parse(
				fields.get("providerConfigCanonicalTuple") + "\n");
		if (!sha256(providerConfig.canonicalBytes()).equals(fields.get("providerConfigSha256"))) {
			throw new ProtocolFailure("provider config digest mismatch");
		}
		JavaRuntimeId runtimeId = JavaRuntimeId.parse(fields.get("javaRuntimeId") + "\n");
		return new ExecutionBinding(
				expectedExecutionId,
				fields.get("specRef"),
				fields.get("implementationRef"),
				fields.get("bundleTreeSha256"),
				fields.get("manifestSha256"),
				fields.get("launcherSha256"),
				fields.get("validatorNodeVersion"),
				fields.get("validatorNodeBinarySha256"),
				runtimeId,
				fields.get("javaBinarySha256"),
				providerConfig,
				fields.get("providerConfigSha256"),
				sha256(exactBytes.getBytes(StandardCharsets.UTF_8)),
				exactBytes);
	}

	private static List<String> preconditionTextBlocks(String recordText) {
		String normalized = recordText.replace("\r\n", "\n");
		String[] lines = normalized.split("\n", -1);
		boolean inPreconditions = false;
		boolean inFence = false;
		StringBuilder block = null;
		List<String> blocks = new ArrayList<>();
		for (String line : lines) {
			if (!inPreconditions) {
				inPreconditions = line.equals("## Preconditions");
				continue;
			}
			if (!inFence && line.startsWith("## ")) {
				break;
			}
			if (!inFence && line.equals("```text")) {
				inFence = true;
				block = new StringBuilder();
				continue;
			}
			if (inFence && line.equals("```")) {
				inFence = false;
				blocks.add(block.toString());
				block = null;
				continue;
			}
			if (inFence) {
				block.append(line).append('\n');
			}
		}
		if (inFence) {
			throw new ProtocolFailure("unterminated execution binding block");
		}
		return blocks;
	}

	private static Map<String, String> parseOrderedFields(String bytes, List<String> keys) {
		String[] lines = bytes.split("\n", -1);
		if (lines.length != keys.size() + 1 || !lines[lines.length - 1].isEmpty()) {
			throw new ProtocolFailure("binding line count mismatch");
		}
		Map<String, String> result = new LinkedHashMap<>();
		for (int index = 0; index < keys.size(); index++) {
			String prefix = keys.get(index) + ": ";
			if (!lines[index].startsWith(prefix) || lines[index].length() == prefix.length()) {
				throw new ProtocolFailure("binding field order mismatch");
			}
			result.put(keys.get(index), lines[index].substring(prefix.length()));
		}
		return result;
	}

	static ProviderConfig providerConfigFrom(Function<String, String> environment) {
		Map<String, Object> values = new LinkedHashMap<>();
		for (String key : CONFIG_KEYS) {
			String value = environment.apply(key);
			if (value == null) {
				throw new ProtocolFailure("provider config is incomplete");
			}
			values.put(key, switch (key) {
				case "EXTRACTION_PROVIDERS_ENABLED", "APIFY_ENABLED",
						"MODEL_INFERENCE_ENABLED", "PLACE_RESOLUTION_ENABLED",
						"KAKAO_LOCAL_ENABLED" -> {
					if (!"true".equals(value)) {
						throw new ProtocolFailure("provider enablement mismatch");
					}
					yield Boolean.TRUE;
				}
				case "APIFY_ACTOR_BUILD" -> {
					requireMatch(value, ACTOR_BUILD, "actor build");
					yield value;
				}
				case "APIFY_MAX_TOTAL_CHARGE_USD" -> {
					requireMatch(value, CHARGE, "Apify cost cap");
					yield value;
				}
				default -> throw new IllegalStateException("unknown provider config key");
			});
		}
		return ProviderConfig.fromValues(values);
	}

	static JavaRuntimeId currentRuntimeId() {
		Map<String, String> values = new LinkedHashMap<>();
		for (String key : RUNTIME_KEYS) {
			String value = System.getProperty(key);
			if (value == null || value.isBlank()) {
				throw new ProtocolFailure("Java runtime identity is incomplete");
			}
			values.put(key, value);
		}
		return JavaRuntimeId.fromValues(values);
	}

	static String sha256(byte[] bytes) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
			return "sha256:" + java.util.HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 unavailable", exception);
		}
	}

	private static JsonNode parseSingle(byte[] bytes) {
		try (JsonParser parser = JSON.createParser(bytes)) {
			if (parser.nextToken() == null) {
				throw new ProtocolFailure("empty JSON document");
			}
			JsonNode root = JSON.readTree(parser);
			if (parser.nextToken() != null) {
				throw new ProtocolFailure("multiple JSON documents");
			}
			return root;
		}
		catch (ProtocolFailure failure) {
			throw failure;
		}
		catch (Exception exception) {
			throw new ProtocolFailure("invalid JSON document");
		}
	}

	private static void requireObjectKeys(JsonNode node, List<String> keys) {
		if (node == null || !node.isObject()) {
			throw new ProtocolFailure("JSON object required");
		}
		List<String> actual = new ArrayList<>();
		actual.addAll(node.propertyNames());
		if (!actual.equals(keys)) {
			throw new ProtocolFailure("JSON field set or order mismatch");
		}
	}

	private static String requiredText(JsonNode object, String field) {
		JsonNode value = object.get(field);
		if (value == null || !value.isString() || value.stringValue().isEmpty()) {
			throw new ProtocolFailure("required text field missing");
		}
		return value.stringValue();
	}

	private static void requireMatch(String value, Pattern pattern, String label) {
		if (value == null || !pattern.matcher(value).matches()) {
			throw new ProtocolFailure(label + " mismatch");
		}
	}

	record ManifestCase(String caseId, String url, NormalizedInstagramUrl normalized) {

		ManifestCase {
			Objects.requireNonNull(caseId, "caseId");
			Objects.requireNonNull(url, "url");
			Objects.requireNonNull(normalized, "normalized");
		}
	}

	record Manifest(String executionId, List<ManifestCase> cases, String sha256, byte[] exactBytes) {

		Manifest {
			cases = List.copyOf(cases);
			exactBytes = exactBytes.clone();
		}

		@Override
		public byte[] exactBytes() {
			return this.exactBytes.clone();
		}
	}

	record ExecutionBinding(
			String executionId,
			String specRef,
			String implementationRef,
			String bundleTreeSha256,
			String manifestSha256,
			String launcherSha256,
			String validatorNodeVersion,
			String validatorNodeBinarySha256,
			JavaRuntimeId javaRuntimeId,
			String javaBinarySha256,
			ProviderConfig providerConfig,
			String providerConfigSha256,
			String bindingSha256,
			String exactBlock) {

		ExecutionBinding {
			Objects.requireNonNull(javaRuntimeId, "javaRuntimeId");
			Objects.requireNonNull(providerConfig, "providerConfig");
		}
	}

	record ProviderConfig(
			boolean extractionProvidersEnabled,
			boolean apifyEnabled,
			String apifyActorBuild,
			String apifyMaxTotalChargeUsd,
			boolean modelInferenceEnabled,
			boolean placeResolutionEnabled,
			boolean kakaoLocalEnabled,
			byte[] canonicalBytes) {

		ProviderConfig {
			canonicalBytes = canonicalBytes.clone();
		}

		static ProviderConfig parse(String canonical) {
			byte[] bytes = canonical.getBytes(StandardCharsets.UTF_8);
			JsonNode root = parseSingle(bytes);
			requireObjectKeys(root, CONFIG_KEYS);
			Map<String, Object> values = new LinkedHashMap<>();
			for (String key : CONFIG_KEYS) {
				JsonNode value = root.get(key);
				if (key.equals("APIFY_ACTOR_BUILD") || key.equals("APIFY_MAX_TOTAL_CHARGE_USD")) {
					if (!value.isString()) {
						throw new ProtocolFailure("provider config type mismatch");
					}
					values.put(key, value.stringValue());
				}
				else {
					if (!value.isBoolean()) {
						throw new ProtocolFailure("provider config type mismatch");
					}
					values.put(key, value.booleanValue());
				}
			}
			ProviderConfig parsed = fromValues(values);
			if (!Arrays.equals(parsed.canonicalBytes, bytes)) {
				throw new ProtocolFailure("provider config canonical bytes mismatch");
			}
			return parsed;
		}

		private static ProviderConfig fromValues(Map<String, Object> values) {
			if (!Boolean.TRUE.equals(values.get("EXTRACTION_PROVIDERS_ENABLED"))
					|| !Boolean.TRUE.equals(values.get("APIFY_ENABLED"))
					|| !Boolean.TRUE.equals(values.get("MODEL_INFERENCE_ENABLED"))
					|| !Boolean.TRUE.equals(values.get("PLACE_RESOLUTION_ENABLED"))
					|| !Boolean.TRUE.equals(values.get("KAKAO_LOCAL_ENABLED"))) {
				throw new ProtocolFailure("provider enablement mismatch");
			}
			String build = (String) values.get("APIFY_ACTOR_BUILD");
			String charge = (String) values.get("APIFY_MAX_TOTAL_CHARGE_USD");
			requireMatch(build, ACTOR_BUILD, "actor build");
			requireMatch(charge, CHARGE, "Apify cost cap");
			String canonical = "{\"EXTRACTION_PROVIDERS_ENABLED\":true,"
					+ "\"APIFY_ENABLED\":true,"
					+ "\"APIFY_ACTOR_BUILD\":\"" + build + "\","
					+ "\"APIFY_MAX_TOTAL_CHARGE_USD\":\"" + charge + "\","
					+ "\"MODEL_INFERENCE_ENABLED\":true,"
					+ "\"PLACE_RESOLUTION_ENABLED\":true,"
					+ "\"KAKAO_LOCAL_ENABLED\":true}\n";
			return new ProviderConfig(true, true, build, charge, true, true, true,
					canonical.getBytes(StandardCharsets.UTF_8));
		}

		@Override
		public byte[] canonicalBytes() {
			return this.canonicalBytes.clone();
		}
	}

	record JavaRuntimeId(Map<String, String> values, byte[] canonicalBytes) {

		JavaRuntimeId {
			values = Map.copyOf(values);
			canonicalBytes = canonicalBytes.clone();
		}

		static JavaRuntimeId parse(String canonical) {
			byte[] bytes = canonical.getBytes(StandardCharsets.UTF_8);
			JsonNode root = parseSingle(bytes);
			requireObjectKeys(root, RUNTIME_KEYS);
			Map<String, String> values = new LinkedHashMap<>();
			for (String key : RUNTIME_KEYS) {
				values.put(key, requiredText(root, key));
			}
			JavaRuntimeId parsed = fromValues(values);
			if (!Arrays.equals(parsed.canonicalBytes, bytes)) {
				throw new ProtocolFailure("Java runtime canonical bytes mismatch");
			}
			return parsed;
		}

		private static JavaRuntimeId fromValues(Map<String, String> values) {
			if (!"21".equals(values.get("java.specification.version"))) {
				throw new ProtocolFailure("Java specification version mismatch");
			}
			StringBuilder canonical = new StringBuilder("{");
			for (int index = 0; index < RUNTIME_KEYS.size(); index++) {
				String key = RUNTIME_KEYS.get(index);
				String value = values.get(key);
				if (value == null || value.isBlank() || value.indexOf('"') >= 0
						|| value.indexOf('\\') >= 0 || value.indexOf('\n') >= 0
						|| value.indexOf('\r') >= 0) {
					throw new ProtocolFailure("Java runtime value mismatch");
				}
				if (index > 0) {
					canonical.append(',');
				}
				canonical.append('"').append(key).append("\":\"")
					.append(value).append('"');
			}
			canonical.append("}\n");
			return new JavaRuntimeId(new LinkedHashMap<>(values),
					canonical.toString().getBytes(StandardCharsets.UTF_8));
		}

		String canonicalLine() {
			return new String(this.canonicalBytes, StandardCharsets.UTF_8).stripTrailing();
		}

		@Override
		public byte[] canonicalBytes() {
			return this.canonicalBytes.clone();
		}
	}

	static final class ProtocolFailure extends RuntimeException {

		ProtocolFailure(String message) {
			super(message);
		}

		@Override
		public synchronized Throwable fillInStackTrace() {
			return this;
		}
	}
}
