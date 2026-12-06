package com.pinpop.placeenrichment.evaluation.runner;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateProfile;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Closed, test-classpath-only input contract for one separately approved live attempt. */
final class EvaluationRunProtocol {

	static final String AUTHORITY_VERSION = "place-enrichment-evaluation-authority-format-run-authority.v1";
	static final String SUCCESSOR_AUTHORITY_VERSION =
			"place-enrichment-search-source-fallback-run-authority.v1";
	static final String MAP_FIRST_AUTHORITY_VERSION = "place-enrichment-kakao-map-first-keywords-run-authority.v1";
	static final String MAP_REPAIR_AUTHORITY_VERSION = "place-enrichment-map-first-price-keyword-repair-run-authority.v1";
	static final String LEGACY_AUTHORITY_VERSION = "place-enrichment-search-selection-relaxation-run-authority.v1";
	static final String CORPUS_VERSION = "place-enrichment-search10-corpus.v1";
	static final String BASELINE_VERSION = "place-enrichment-research-baseline.v1";
	static final String BASELINE_PRODUCER_VERSION =
			"place-enrichment-research-baseline-producer.v1";
	static final String RETRY_PREDECESSOR_VERSION =
			"place-enrichment-search10-attempt-receipt.v3";
	static final String CLEANUP_VERSION = "place-enrichment-evidence-cleanup.v3";
	static final String FEATURE_SLUG = "place-enrichment-evaluation-authority-format";
	static final String SUCCESSOR_FEATURE_SLUG = "place-enrichment-search-source-fallback";
	static final String MAP_FIRST_FEATURE_SLUG = "place-enrichment-kakao-map-first-keywords";
	static final String MAP_REPAIR_FEATURE_SLUG = "place-enrichment-map-first-price-keyword-repair";
	static final String PARKING_REPAIR_FEATURE_SLUG = "place-enrichment-conflict-priority-parking-repair";
	static final String PREVIOUS_SUCCESSOR_FEATURE_SLUG = "place-enrichment-conflict-priority-evaluation";
	static final String OLDER_SUCCESSOR_FEATURE_SLUG = "place-enrichment-conflict-menu-evaluation";
	static final String LEGACY_FEATURE_SLUG = "place-enrichment-search-selection-relaxation";
	static final String AUTHORITY_HEADING = "## Evaluation Authority";
	static final int MAX_CALLS_PER_CASE = 10;

	private static final Set<String> AUTHORITY_KEYS = Set.of(
			"schemaVersion", "phase", "attemptKind", "reviewedImplementationRef",
			"runnerSourceDigest", "artifactDigest", "corpusDigest", "caseCount",
			"operations", "tavilyCredentialRef", "geminiCredentialRef", "terms", "pricing",
			"attemptBudgetUsd", "availableCreditsUsd",
			"callCap", "operationalTimeoutSeconds", "predecessorExecutionId",
			"priorSpendUsd", "priorSpendUpperBoundUsd", "researchBaseline",
			"evidenceReview", "pilotReportDigest", "pilotApprovalReference",
			"pilotReviewCleanupDigest");
	private static final Set<String> OPERATION_KEYS = Set.of(
			"provider", "operation", "identity", "endpoint", "timeoutMillis",
			"maximumUsdPerCall");
	private static final Set<String> TERMS_KEYS = Set.of(
			"providerAuthorityConfirmed", "modelInputAllowed",
			"crossProviderCombinationAllowed", "retentionReviewed", "dataUseReviewed",
			"zdrReviewed", "chatReviewInputAndRetentionAllowed");
	private static final Set<String> PRICING_KEYS = Set.of(
			"observedAt", "validUntil", "currency", "basisDigest",
			"tavilyUsdPerCredit", "flashInputUsdPerMillionTokens",
			"flashOutputUsdPerMillionTokens");
	private static final Set<String> BASELINE_BINDING_KEYS = Set.of(
			"contentDigest", "producerExecutionId", "producerImplementationRef",
			"artifactDigest", "corpusDigest", "profileVersion", "pricingBasisDigest",
			"costUsd");
	private static final Set<String> REVIEW_KEYS = Set.of(
			"enabled", "sampleCap", "byteCap", "lifetimeSeconds");
	private static final Set<String> CORPUS_KEYS = Set.of("schemaVersion", "phase", "cases");
	private static final Set<String> CASE_KEYS = Set.of(
			"reportCaseId", "providerPlaceId", "name", "branchName", "roadAddress",
			"lotAddress", "category", "observedAt");
	private static final Set<String> BASELINE_KEYS = Set.of(
			"schemaVersion", "producerExecutionId", "producerImplementationRef",
			"artifactDigest", "corpusDigest", "profileVersion", "pricingBasisDigest",
			"costUsd");
	private static final Set<String> BASELINE_PRODUCER_KEYS = Set.of(
			"schemaVersion", "contentDigest", "producerExecutionId",
			"producerImplementationRef", "artifactDigest", "corpusDigest", "profileVersion",
			"pricingBasisDigest", "costUsd");
	private static final Set<String> RETRY_PREDECESSOR_KEYS = Set.of(
			"schemaVersion", "executionId", "phase", "attemptKind",
			"reviewedImplementationRef", "artifactDigest", "corpusDigest",
			"pricingBasisDigest", "reportDigest", "costKind", "chargedUsd",
			"knownActualLowerBoundUsd", "primarySpendUsd", "retrySpendUsd");
	private static final Set<String> CLEANUP_KEYS = Set.of(
			"schemaVersion", "pilotExecutionId", "bundleDigest", "sealed",
			"reviewComplete", "cleanedAt");
	private static final ObjectMapper JSON = JsonMapper.builder().build();

	private EvaluationRunProtocol() { }

	static ParsedRecord readRecord(Path repository, Path recordPath) {
		Path record = regularFile(recordPath, "execution record");
		String relative = unix(repository.toAbsolutePath().normalize().relativize(record));
		if (relative.startsWith("docs/executions/" + MAP_REPAIR_FEATURE_SLUG + "/"))
			return readRecordForFeature(repository, recordPath, MAP_REPAIR_FEATURE_SLUG, MAP_REPAIR_AUTHORITY_VERSION);
		if (relative.startsWith("docs/executions/" + MAP_FIRST_FEATURE_SLUG + "/"))
			return readRecordForFeature(repository, recordPath, MAP_FIRST_FEATURE_SLUG, MAP_FIRST_AUTHORITY_VERSION);
		if (relative.startsWith("docs/executions/" + SUCCESSOR_FEATURE_SLUG + "/"))
			return readRecordForFeature(repository, recordPath, SUCCESSOR_FEATURE_SLUG,
					SUCCESSOR_AUTHORITY_VERSION);
		return readRecordForFeature(repository, recordPath, FEATURE_SLUG, AUTHORITY_VERSION);
	}

	/** The old Pilot is cleanup-only; it cannot authorize a new provider run. */
	static ParsedRecord readCleanupRecord(Path repository, Path recordPath) {
		Path record = regularFile(recordPath, "execution record");
		String relative = unix(repository.toAbsolutePath().normalize().relativize(record));
		if (relative.startsWith("docs/executions/" + PARKING_REPAIR_FEATURE_SLUG + "/"))
			return readRecordForFeature(repository, recordPath, PARKING_REPAIR_FEATURE_SLUG,
					"place-enrichment-conflict-priority-parking-repair-run-authority.v1");
		if (relative.startsWith("docs/executions/" + PREVIOUS_SUCCESSOR_FEATURE_SLUG + "/"))
			return readRecordForFeature(repository, recordPath, PREVIOUS_SUCCESSOR_FEATURE_SLUG,
					"place-enrichment-conflict-priority-evaluation-run-authority.v1");
		if (relative.startsWith("docs/executions/" + OLDER_SUCCESSOR_FEATURE_SLUG + "/"))
			return readRecordForFeature(repository, recordPath, OLDER_SUCCESSOR_FEATURE_SLUG,
					"place-enrichment-conflict-menu-evaluation-run-authority.v1");
		if (relative.equals("docs/executions/" + LEGACY_FEATURE_SLUG + "/pilot-002.md")
				|| relative.equals("docs/executions/" + LEGACY_FEATURE_SLUG + "/pilot-003.md")) {
			return readRecordForFeature(repository, recordPath, LEGACY_FEATURE_SLUG,
					LEGACY_AUTHORITY_VERSION);
		}
		return readRecord(repository, recordPath);
	}

	private static ParsedRecord readRecordForFeature(Path repository, Path recordPath,
			String featureSlug, String authorityVersion) {
		Path record = regularFile(recordPath, "execution record");
		String relative = unix(repository.toAbsolutePath().normalize().relativize(record));
		require(relative.matches("docs/executions/" + featureSlug
				+ "/[a-z0-9]+(?:-[a-z0-9]+)*\\.md"), "execution record path is invalid");
		String value = readUtf8(record, "execution record");
		require(value.indexOf('\r') < 0, "execution record must use LF line endings");
		String executionId = codeLiteral(metadata(value, "Execution ID"), "execution ID");
		require(relative.endsWith("/" + executionId + ".md"), "execution ID and path disagree");
		require("Approved".equals(metadata(value, "Status")), "execution record is not Approved");
		require("Approved".equals(metadata(value, "Execution approval")),
				"execution approval is not Approved");
		require(("`" + featureSlug + "`").equals(metadata(value, "Feature slug")),
				"execution record feature is invalid");
		String specRef = metadata(value, "Spec ref");
		require(fullSha(specRef), "execution record spec ref is invalid");
		String command = "bash scripts/run-place-enrichment-search-llm-evaluation.sh " + relative;
		require(command.equals(metadata(value, "Execution command")),
				"execution command is not the canonical evaluation launcher");
		// The successor keeps the generic execution template's fixed H2 set.
		// Its closed authority JSON is the first fence in Intent.
		String authority = (featureSlug.equals(MAP_REPAIR_FEATURE_SLUG) || featureSlug.equals(MAP_FIRST_FEATURE_SLUG)
				|| featureSlug.equals(SUCCESSOR_FEATURE_SLUG)
				|| featureSlug.equals(PARKING_REPAIR_FEATURE_SLUG)
				|| featureSlug.equals(PREVIOUS_SUCCESSOR_FEATURE_SLUG)
				|| featureSlug.equals(OLDER_SUCCESSOR_FEATURE_SLUG))
				? fencedSection(value, "## Intent")
				: featureSlug.equals(FEATURE_SLUG)
						? canonicalAuthoritySection(value)
						: fencedSection(value, AUTHORITY_HEADING);
		return new ParsedRecord(record, relative, executionId, specRef,
				parseAuthority(authority, authorityVersion));
	}

	static Corpus readCorpus(Path corpusPath) {
		Path path = regularFile(corpusPath, "corpus");
		byte[] raw = bytes(path, "corpus", 1_048_576);
		JsonNode root = parseJson(raw, "corpus");
		requireKeys(root, CORPUS_KEYS, "corpus");
		require(CORPUS_VERSION.equals(text(root, "schemaVersion")),
				"corpus schema version is invalid");
		Phase phase = enumValue(Phase.class, root.get("phase"), "corpus phase");
		JsonNode casesNode = root.get("cases");
		require(casesNode != null && casesNode.isArray() && !casesNode.isEmpty(),
				"corpus cases are required");
		List<CaseInput> cases = new ArrayList<>();
		Set<String> reportIds = new HashSet<>();
		Set<String> providerIds = new HashSet<>();
		for (int caseIndex = 0; caseIndex < casesNode.size(); caseIndex++) {
			JsonNode node = casesNode.get(caseIndex);
			require(node != null && node.isObject(), "corpus case must be an object");
			requireKeys(node, CASE_KEYS, "corpus case");
			String reportCaseId = token(text(node, "reportCaseId"), "reportCaseId", 96);
			String providerPlaceId = text(node, "providerPlaceId");
			require(providerPlaceId.matches("[1-9][0-9]{0,31}"),
					"provider place ID is not canonical");
			require(reportCaseId.equals("case-" + (caseIndex + 1)),
					"report case ID must match the opaque corpus ordinal");
			require(reportIds.add(reportCaseId), "duplicate report case ID");
			require(providerIds.add(providerPlaceId), "duplicate provider place ID");
			Instant observedAt = instant(text(node, "observedAt"), "observedAt");
			require(observedAt.equals(observedAt.truncatedTo(ChronoUnit.SECONDS)),
					"observedAt must be second-normalized");
			Target target = new Target(text(node, "name"), nullableText(node, "roadAddress"),
					nullableText(node, "lotAddress"), nullableText(node, "category"), observedAt);
			cases.add(new CaseInput(reportCaseId, providerPlaceId, target,
					nullableText(node, "branchName")));
		}
		return new Corpus(path, phase, cases, sha256(raw));
	}

	static Authority parseAuthority(String json) {
		return parseAuthority(json, AUTHORITY_VERSION);
	}

	private static Authority parseAuthority(String json, String authorityVersion) {
		JsonNode root = parseJson(json.getBytes(StandardCharsets.UTF_8), "evaluation authority");
		requireKeys(root, AUTHORITY_KEYS, "evaluation authority");
		require(authorityVersion.equals(text(root, "schemaVersion")),
				"evaluation authority version is invalid");
		Phase phase = enumValue(Phase.class, root.get("phase"), "phase");
		AttemptKind attempt = enumValue(AttemptKind.class, root.get("attemptKind"), "attempt kind");
		String reviewedRef = sha(text(root, "reviewedImplementationRef"), "reviewed ref");
		String sourceDigest = digest(text(root, "runnerSourceDigest"), "runner source digest");
		String artifactDigest = digest(text(root, "artifactDigest"), "artifact digest");
		String corpusDigest = digest(text(root, "corpusDigest"), "corpus digest");
		int caseCount = positiveInt(root.get("caseCount"), "case count");

		JsonNode operationNode = object(root, "operations");
		boolean repair = MAP_REPAIR_AUTHORITY_VERSION.equals(authorityVersion);
		Set<Operation> permitted = repair ? Set.of(Operation.values()) : legacyOperations();
		require(operationNode.size() == permitted.size(),
				"operation authority is incomplete");
		Map<Operation, OperationBinding> operations = new EnumMap<>(Operation.class);
		for (Operation operation : permitted) {
			JsonNode binding = operationNode.get(operation.name());
			require(binding != null && binding.isObject(), "operation authority is missing");
			requireKeys(binding, OPERATION_KEYS, "operation authority");
			OperationBinding parsed = new OperationBinding(text(binding, "provider"),
					text(binding, "operation"), text(binding, "identity"),
					URI.create(text(binding, "endpoint")),
					Duration.ofMillis(positiveLong(binding.get("timeoutMillis"), "operation timeout")),
					money(binding, "maximumUsdPerCall", false));
			require(parsed.equals(expectedBinding(operation, parsed.timeout(),
					parsed.maximumUsdPerCall())), "operation identity or endpoint is not canonical");
			operations.put(operation, parsed);
		}
		if (repair) for (Operation operation : permitted) {
			int seconds = switch (operation) {
				case MAP_EXTRACT -> 60;
				case BASIC_EXTRACT, ADVANCED_EXTRACT -> 10;
				case SEARCH -> 8;
				case FLASH -> 30;
			};
			require(operations.get(operation).timeout().equals(Duration.ofSeconds(seconds)),
					"operation timeout must match the approved stage policy");
		}
		String tavilyCredentialRef = credentialRef(text(root, "tavilyCredentialRef"),
				"TAVILY_API_KEY");
		String geminiCredentialRef = credentialRef(text(root, "geminiCredentialRef"),
				"GEMINI_API_KEY");

		JsonNode termsNode = object(root, "terms");
		requireKeys(termsNode, TERMS_KEYS, "terms");
		Terms terms = new Terms(booleanValue(termsNode, "providerAuthorityConfirmed"),
				booleanValue(termsNode, "modelInputAllowed"),
				booleanValue(termsNode, "crossProviderCombinationAllowed"),
				booleanValue(termsNode, "retentionReviewed"),
				booleanValue(termsNode, "dataUseReviewed"),
				booleanValue(termsNode, "zdrReviewed"),
				booleanValue(termsNode, "chatReviewInputAndRetentionAllowed"));

		JsonNode pricingNode = object(root, "pricing");
		requireKeys(pricingNode, PRICING_KEYS, "pricing");
		Instant priceObserved = instant(text(pricingNode, "observedAt"), "pricing observedAt");
		Instant priceValid = instant(text(pricingNode, "validUntil"), "pricing validUntil");
		require(priceValid.isAfter(priceObserved), "pricing validity is invalid");
		require("USD".equals(text(pricingNode, "currency")), "pricing currency must be USD");
		Pricing pricing = new Pricing(priceObserved, priceValid,
				digest(text(pricingNode, "basisDigest"), "pricing basis digest"),
				money(pricingNode, "tavilyUsdPerCredit", false),
				money(pricingNode, "flashInputUsdPerMillionTokens", false),
				money(pricingNode, "flashOutputUsdPerMillionTokens", false));

		BigDecimal budget = money(root, "attemptBudgetUsd", true);
		BigDecimal credits = money(root, "availableCreditsUsd", true);
		int callCap = positiveInt(root.get("callCap"), "call cap");
		Duration timeout = Duration.ofSeconds(positiveLong(root.get("operationalTimeoutSeconds"),
				"operational timeout"));
		require(timeout.compareTo(Duration.ofDays(7)) <= 0,
				"operational timeout exceeds the technical cap");

		String predecessor = nullableToken(root, "predecessorExecutionId");
		BigDecimal priorSpend = nullableMoney(root, "priorSpendUsd");
		BigDecimal priorUpper = nullableMoney(root, "priorSpendUpperBoundUsd");
		if (attempt == AttemptKind.PRIMARY) {
			require(predecessor == null && priorSpend == null && priorUpper == null,
					"primary attempt cannot carry retry provenance");
		}
		else {
			require(predecessor != null && priorUpper != null,
					"retry attempt requires predecessor and prior upper bound");
			require(priorSpend == null || priorSpend.compareTo(priorUpper) <= 0,
					"prior spend exceeds its upper bound");
		}

		BaselineBinding baseline = root.get("researchBaseline").isNull() ? null
				: parseBaselineBinding(object(root, "researchBaseline"));
		ReviewPolicy review = parseReviewPolicy(object(root, "evidenceReview"));
		require(phase == Phase.PILOT || !review.enabled(),
				"Full cannot create a raw evidence review bundle");
		String pilotDigest = nullableDigest(root, "pilotReportDigest");
		String pilotApproval = nullableBounded(root, "pilotApprovalReference", 1_024);
		String cleanupDigest = nullableDigest(root, "pilotReviewCleanupDigest");
		if (phase == Phase.FULL) {
			require(pilotDigest != null && pilotApproval != null && cleanupDigest != null,
					"Full requires Pilot report, review approval, and cleanup provenance");
		}
		else {
			require(pilotDigest == null && pilotApproval == null && cleanupDigest == null,
					"Pilot cannot carry Full provenance");
		}
		return new Authority(phase, attempt, reviewedRef, sourceDigest, artifactDigest,
				corpusDigest, caseCount, operations, tavilyCredentialRef, geminiCredentialRef,
				terms, pricing, budget, credits, callCap,
				timeout, predecessor, priorSpend, priorUpper, baseline, review, pilotDigest,
				pilotApproval, cleanupDigest, repair || MAP_FIRST_AUTHORITY_VERSION.equals(authorityVersion));
	}

	static OperationBinding expectedBinding(Operation operation, Duration timeout,
			BigDecimal maximumUsdPerCall) {
		return switch (operation) {
			case SEARCH -> new OperationBinding("TAVILY", "SEARCH", "basic-search-v1",
					URI.create("https://api.tavily.com/search"), timeout, maximumUsdPerCall);
			case BASIC_EXTRACT -> new OperationBinding("TAVILY", "EXTRACT", "basic-extract-v1",
					URI.create("https://api.tavily.com/extract"), timeout, maximumUsdPerCall);
			case ADVANCED_EXTRACT -> new OperationBinding("TAVILY", "EXTRACT", "advanced-extract-v1",
					URI.create("https://api.tavily.com/extract"), timeout, maximumUsdPerCall);
			case MAP_EXTRACT -> new OperationBinding("TAVILY", "EXTRACT", "kakao-advanced-extract-v2",
					URI.create("https://api.tavily.com/extract"), timeout, maximumUsdPerCall);
			case FLASH -> new OperationBinding("GEMINI", "GENERATE_CONTENT",
					EvaluationCandidateProfile.MODEL_ID,
					URI.create(GeminiProtocol.PRODUCTION_BASE_URI
							+ GeminiProtocol.endpointPath(EvaluationCandidateProfile.MODEL_ID)),
					timeout, maximumUsdPerCall);
		};
	}

	static ResearchBaseline readBaseline(Path path, BaselineBinding binding) {
		if (binding == null) {
			require(path == null, "unapproved Research baseline input is present");
			return null;
		}
		Path file = regularFile(path, "Research baseline");
		byte[] raw = bytes(file, "Research baseline", 1_048_576);
		require(sha256(raw).equals(binding.contentDigest()),
				"Research baseline content digest disagrees with approval");
		JsonNode root = parseJson(raw, "Research baseline");
		requireKeys(root, BASELINE_KEYS, "Research baseline");
		require(BASELINE_VERSION.equals(text(root, "schemaVersion")),
				"Research baseline version is invalid");
		ResearchBaseline result = new ResearchBaseline(file, text(root, "producerExecutionId"),
				sha(text(root, "producerImplementationRef"), "baseline producer ref"),
				digest(text(root, "artifactDigest"), "baseline artifact digest"),
				digest(text(root, "corpusDigest"), "baseline corpus digest"),
				token(text(root, "profileVersion"), "baseline profile", 128),
				digest(text(root, "pricingBasisDigest"), "baseline pricing basis"),
				money(root, "costUsd", true), sha256(raw));
		require(binding.matches(result), "Research baseline provenance is not approved");
		return result;
	}

	static BaselineProducerRecord verifyBaselineProducerRecord(byte[] raw,
			ResearchBaseline baseline) {
		require(raw != null && raw.length > 0 && raw.length <= 4 * 1_048_576,
				"Research baseline producer record is outside its byte cap");
		String value = new String(raw, StandardCharsets.UTF_8);
		require(value.indexOf('\r') < 0,
				"Research baseline producer record must use LF line endings");
		require("Executed".equals(metadata(value, "Status")),
				"Research baseline producer record is not Executed");
		require(baseline.producerExecutionId().equals(
				codeLiteral(metadata(value, "Execution ID"), "baseline producer execution ID")),
				"Research baseline producer execution ID disagrees");
		require("Approved".equals(metadata(value, "Execution approval")),
				"Research baseline producer execution was not approved");
		require("Pass".equals(metadata(value, "Result"))
				&& "0".equals(metadata(value, "Exit code")),
				"Research baseline producer execution did not pass");
		String approvalCommit = sha(metadata(value, "Approval commit"),
				"baseline producer approval commit");
		JsonNode receipt = parseJson(fencedSection(value, "## Result Summary")
				.getBytes(StandardCharsets.UTF_8), "Research baseline producer receipt");
		requireKeys(receipt, BASELINE_PRODUCER_KEYS, "Research baseline producer receipt");
		require(BASELINE_PRODUCER_VERSION.equals(text(receipt, "schemaVersion")),
				"Research baseline producer receipt version is invalid");
		BaselineBinding produced = new BaselineBinding(
				digest(text(receipt, "contentDigest"), "baseline producer content digest"),
				token(text(receipt, "producerExecutionId"), "baseline producer execution ID", 128),
				sha(text(receipt, "producerImplementationRef"), "baseline producer ref"),
				digest(text(receipt, "artifactDigest"), "baseline producer artifact digest"),
				digest(text(receipt, "corpusDigest"), "baseline producer corpus digest"),
				token(text(receipt, "profileVersion"), "baseline producer profile", 128),
				digest(text(receipt, "pricingBasisDigest"), "baseline producer pricing basis"),
				money(receipt, "costUsd", true));
		require(produced.matches(baseline),
				"Research baseline producer receipt disagrees with the artifact");
		return new BaselineProducerRecord(approvalCommit);
	}

	static void verifyBaselineProducerApproval(byte[] raw, ResearchBaseline baseline) {
		require(raw != null && raw.length > 0 && raw.length <= 4 * 1_048_576,
				"Research baseline producer approval is outside its byte cap");
		String value = new String(raw, StandardCharsets.UTF_8);
		require(value.indexOf('\r') < 0,
				"Research baseline producer approval must use LF line endings");
		require("Approved".equals(metadata(value, "Status"))
				&& "Approved".equals(metadata(value, "Execution approval")),
				"Research baseline producer approval snapshot is invalid");
		require(baseline.producerExecutionId().equals(
				codeLiteral(metadata(value, "Execution ID"), "baseline producer execution ID")),
				"Research baseline producer approval belongs to another execution");
	}

	static RetryPredecessor verifyRetryPredecessorRecord(byte[] raw,
			ParsedRecord retryRecord) {
		require(raw != null && raw.length > 0 && raw.length <= 4 * 1_048_576,
				"retry predecessor record is outside its byte cap");
		String value = new String(raw, StandardCharsets.UTF_8);
		require(value.indexOf('\r') < 0, "retry predecessor record must use LF line endings");
		Authority retry = retryRecord.authority();
		require(retry.attemptKind() == AttemptKind.RETRY,
				"retry predecessor verification requires a retry attempt");
		String predecessorId = codeLiteral(metadata(value, "Execution ID"),
				"retry predecessor execution ID");
		require(predecessorId.equals(retry.predecessorExecutionId())
				&& !predecessorId.equals(retryRecord.executionId()),
				"retry predecessor execution ID disagrees or self-references");
		String status = metadata(value, "Status");
		String result = metadata(value, "Result");
		String exitCode = metadata(value, "Exit code");
		boolean executed = "Executed".equals(status) && "Pass".equals(result)
				&& "0".equals(exitCode);
		boolean failed = "Failed".equals(status) && "Fail".equals(result)
				&& ("Unknown".equals(exitCode) || exitCode.matches("[0-9]+"));
		require((executed || failed)
				&& "Approved".equals(metadata(value, "Execution approval")),
				"retry predecessor is not a canonical terminal approved execution");
		String featureSlug = featureSlug(retryRecord.relativePath());
		require(("`" + featureSlug + "`").equals(metadata(value, "Feature slug")),
				"retry predecessor feature is invalid");
		String approvalCommit = sha(metadata(value, "Approval commit"),
				"retry predecessor approval commit");
		JsonNode receipt = parseJson(fencedSection(value, "## Result Summary")
				.getBytes(StandardCharsets.UTF_8), "retry predecessor receipt");
		requireKeys(receipt, RETRY_PREDECESSOR_KEYS, "retry predecessor receipt");
		require(RETRY_PREDECESSOR_VERSION.equals(text(receipt, "schemaVersion")),
				"retry predecessor receipt version is invalid");
		require(predecessorId.equals(text(receipt, "executionId")),
				"retry predecessor receipt execution ID disagrees");
		require(retry.phase() == enumValue(Phase.class, receipt.get("phase"),
				"retry predecessor phase")
				&& retry.reviewedImplementationRef().equals(sha(
						text(receipt, "reviewedImplementationRef"),
						"retry predecessor implementation ref"))
				&& retry.artifactDigest().equals(digest(text(receipt, "artifactDigest"),
						"retry predecessor artifact digest"))
				&& retry.corpusDigest().equals(digest(text(receipt, "corpusDigest"),
						"retry predecessor corpus digest"))
				&& retry.pricing().basisDigest().equals(digest(
						text(receipt, "pricingBasisDigest"),
						"retry predecessor pricing basis digest")),
				"retry predecessor provenance disagrees");
		AttemptKind predecessorAttempt = enumValue(AttemptKind.class,
				receipt.get("attemptKind"), "retry predecessor attempt kind");
		String reportDigest = digest(text(receipt, "reportDigest"),
				"retry predecessor report digest");
		String costKind = token(text(receipt, "costKind"),
				"retry predecessor cost kind", 64);
		require(Set.of("ACTUAL", "CONSERVATIVE_UPPER_BOUND").contains(costKind),
				"retry predecessor cost is not bounded");
		BigDecimal charged = money(receipt, "chargedUsd", true);
		BigDecimal knownActual = money(receipt, "knownActualLowerBoundUsd", true);
		BigDecimal primarySpend = money(receipt, "primarySpendUsd", true);
		BigDecimal retrySpend = money(receipt, "retrySpendUsd", true);
		require(knownActual.compareTo(charged) <= 0,
				"retry predecessor known actual cost exceeds charged cost");
		require(primarySpend.add(retrySpend).compareTo(charged) == 0,
				"retry predecessor attempt breakdown disagrees with charged cost");
		if (predecessorAttempt == AttemptKind.PRIMARY) {
			require(primarySpend.compareTo(charged) == 0 && retrySpend.signum() == 0,
					"primary predecessor attempt breakdown is invalid");
		}
		require(retry.priorSpendUpperBoundUsd().compareTo(charged) == 0,
				"retry prior upper bound disagrees with predecessor receipt");
		if ("ACTUAL".equals(costKind)) {
			require(retry.priorSpendUsd() != null
					&& retry.priorSpendUsd().compareTo(charged) == 0
					&& knownActual.compareTo(charged) == 0,
					"retry prior actual spend disagrees with predecessor receipt");
		}
		else {
			require(retry.priorSpendUsd() == null,
					"conservative predecessor cost cannot be declared actual");
		}
		return new RetryPredecessor(predecessorId, predecessorAttempt, reportDigest,
				costKind, charged, knownActual, primarySpend, retrySpend, approvalCommit);
	}

	static void verifyRetryPredecessorApproval(byte[] raw, String executionId) {
		require(raw != null && raw.length > 0 && raw.length <= 4 * 1_048_576,
				"retry predecessor approval is outside its byte cap");
		String value = new String(raw, StandardCharsets.UTF_8);
		require(value.indexOf('\r') < 0,
				"retry predecessor approval must use LF line endings");
		require("Approved".equals(metadata(value, "Status"))
				&& "Approved".equals(metadata(value, "Execution approval"))
				&& executionId.equals(codeLiteral(metadata(value, "Execution ID"),
						"retry predecessor execution ID")),
				"retry predecessor approval snapshot is invalid");
	}

	static CleanupReceipt readCleanup(Path path, String approvedDigest) {
		Path file = regularFile(path, "Pilot cleanup receipt");
		byte[] raw = bytes(file, "Pilot cleanup receipt", 65_536);
		require(sha256(raw).equals(approvedDigest),
				"Pilot cleanup receipt digest disagrees with approval");
		JsonNode root = parseJson(raw, "Pilot cleanup receipt");
		requireKeys(root, CLEANUP_KEYS, "Pilot cleanup receipt");
		require(CLEANUP_VERSION.equals(text(root, "schemaVersion")),
				"Pilot cleanup receipt version is invalid");
		return new CleanupReceipt(text(root, "pilotExecutionId"),
				digest(text(root, "bundleDigest"), "bundle digest"),
				booleanValue(root, "sealed"), booleanValue(root, "reviewComplete"),
				instant(text(root, "cleanedAt"), "cleanedAt"), sha256(raw));
	}

	static BigDecimal ceilUsd(BigDecimal value) {
		return value.setScale(9, RoundingMode.CEILING).stripTrailingZeros();
	}

	static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		}
		catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
	}

	private static BaselineBinding parseBaselineBinding(JsonNode node) {
		requireKeys(node, BASELINE_BINDING_KEYS, "Research baseline binding");
		return new BaselineBinding(digest(text(node, "contentDigest"), "baseline content digest"),
				token(text(node, "producerExecutionId"), "baseline execution ID", 128),
				sha(text(node, "producerImplementationRef"), "baseline producer ref"),
				digest(text(node, "artifactDigest"), "baseline artifact digest"),
				digest(text(node, "corpusDigest"), "baseline corpus digest"),
				token(text(node, "profileVersion"), "baseline profile", 128),
				digest(text(node, "pricingBasisDigest"), "baseline pricing basis"),
				money(node, "costUsd", true));
	}

	private static ReviewPolicy parseReviewPolicy(JsonNode node) {
		requireKeys(node, REVIEW_KEYS, "evidence review policy");
		boolean enabled = booleanValue(node, "enabled");
		int sampleCap = nonnegativeInt(node.get("sampleCap"), "review sample cap");
		long byteCap = nonnegativeLong(node.get("byteCap"), "review byte cap");
		long lifetime = nonnegativeLong(node.get("lifetimeSeconds"), "review lifetime");
		if (enabled) {
			require(sampleCap > 0 && sampleCap <= 18, "review sample cap is invalid");
			require(byteCap > 0 && byteCap <= 16L * 1_048_576, "review byte cap is invalid");
			require(lifetime > 0 && lifetime <= Duration.ofDays(7).toSeconds(),
					"review lifetime is invalid");
		}
		else {
			require(sampleCap == 0 && byteCap == 0 && lifetime == 0,
					"disabled evidence review must have zero caps");
		}
		return new ReviewPolicy(enabled, sampleCap, byteCap, Duration.ofSeconds(lifetime));
	}

	private static String canonicalAuthoritySection(String value) {
		String[] lines = value.split("\n", -1);
		int heading = -1;
		char fenceChar = 0;
		int fenceWidth = 0;
		for (int index = 0; index < lines.length; index++) {
			String line = lines[index];
			String stripped = line.stripLeading();
			int indentation = line.length() - stripped.length();
			if (indentation <= 3 && stripped.length() >= 3
					&& (stripped.charAt(0) == '`' || stripped.charAt(0) == '~')) {
				char marker = stripped.charAt(0);
				int width = 0;
				while (width < stripped.length() && stripped.charAt(width) == marker) {
					width++;
				}
				if (width >= 3 && fenceChar == 0) {
					fenceChar = marker;
					fenceWidth = width;
					continue;
				}
				if (marker == fenceChar && width >= fenceWidth
						&& stripped.substring(width).isBlank()) {
					fenceChar = 0;
					fenceWidth = 0;
					continue;
				}
			}
			if (fenceChar == 0 && line.equals(AUTHORITY_HEADING)) {
				require(heading < 0, "evaluation authority section is duplicated");
				heading = index;
			}
		}
		require(heading >= 0, "evaluation authority section is missing");
		int opening = heading + 1;
		while (opening < lines.length && lines[opening].isBlank()) opening++;
		require(opening + 1 < lines.length
				&& lines[opening].equals("```json"),
				"evaluation authority must be one JSON fence");
		int closing = opening + 1;
		while (closing < lines.length && !lines[closing].equals("```")) {
			closing++;
		}
		require(closing < lines.length && closing > opening + 1,
				"evaluation authority JSON fence is incomplete");
		boolean resultSummaryFound = false;
		for (int index = closing + 1; index < lines.length; index++) {
			if (lines[index].startsWith("## ")) {
				require(lines[index].equals("## Result Summary"),
						"evaluation authority is not followed by Result Summary");
				resultSummaryFound = true;
				break;
			}
			require(lines[index].isBlank(), "evaluation authority has trailing content");
		}
		require(resultSummaryFound, "evaluation authority is not followed by Result Summary");
		StringBuilder json = new StringBuilder();
		for (int index = opening + 1; index < closing; index++) {
			if (json.length() > 0) json.append('\n');
			json.append(lines[index]);
		}
		return json.toString();
	}

	private static String fencedSection(String value, String heading) {
		int at = value.indexOf(heading + "\n");
		require(at >= 0 && value.indexOf(heading + "\n", at + 1) < 0,
				"evaluation authority section is missing or duplicated");
		int fence = at + heading.length() + 1;
		require(value.startsWith("\n```json\n", fence),
				"evaluation authority must be one JSON fence");
		int body = fence + "\n```json\n".length();
		int end = value.indexOf("\n```\n", body);
		require(end > body, "evaluation authority JSON fence is incomplete");
		return value.substring(body, end);
	}

	private static String metadata(String value, String key) {
		String prefix = key + ": ";
		String found = null;
		for (String line : value.split("\\n", -1)) {
			if (line.startsWith(prefix)) {
				require(found == null, "execution metadata is duplicated: " + key);
				found = line.substring(prefix.length());
			}
		}
		require(found != null && !found.isBlank(), "execution metadata is missing: " + key);
		return found;
	}

	private static String codeLiteral(String value, String label) {
		require(value.length() >= 3 && value.charAt(0) == '`'
				&& value.charAt(value.length() - 1) == '`'
				&& value.indexOf('`', 1) == value.length() - 1,
				label + " must be one code literal");
		return token(value.substring(1, value.length() - 1), label, 128);
	}

	private static JsonNode parseJson(byte[] raw, String label) {
		try {
			JsonNode root = JSON.readTree(raw);
			require(root != null && root.isObject(), label + " root must be an object");
			return root;
		}
		catch (ProtocolFailure failure) { throw failure; }
		catch (RuntimeException failure) { throw new ProtocolFailure(label + " is invalid JSON"); }
	}

	private static Path regularFile(Path value, String label) {
		require(value != null, label + " is required");
		Path result = value.toAbsolutePath().normalize();
		require(Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS)
				&& !Files.isSymbolicLink(result), label + " must be a regular file");
		return result;
	}

	private static byte[] bytes(Path path, String label, int cap) {
		try {
			byte[] value = Files.readAllBytes(path);
			require(value.length > 0 && value.length <= cap, label + " is outside its byte cap");
			return value;
		}
		catch (IOException failure) { throw new ProtocolFailure(label + " cannot be read"); }
	}

	private static String readUtf8(Path path, String label) {
		return new String(bytes(path, label, 4 * 1_048_576), StandardCharsets.UTF_8);
	}

	private static void requireKeys(JsonNode node, Set<String> keys, String label) {
		require(node != null && node.isObject(), label + " must be an object");
		Set<String> actual = new HashSet<>();
		actual.addAll(node.propertyNames());
		require(actual.equals(keys), label + " keys are not exact");
	}

	private static JsonNode object(JsonNode root, String key) {
		JsonNode node = root.get(key);
		require(node != null && node.isObject(), key + " must be an object");
		return node;
	}

	private static String text(JsonNode root, String key) {
		JsonNode node = root.get(key);
		require(node != null && node.isTextual(), key + " must be text");
		return node.textValue();
	}

	private static String nullableText(JsonNode root, String key) {
		JsonNode node = root.get(key);
		if (node == null || node.isNull()) return null;
		require(node.isTextual(), key + " must be text or null");
		return node.textValue();
	}

	private static boolean booleanValue(JsonNode root, String key) {
		JsonNode node = root.get(key);
		require(node != null && node.isBoolean(), key + " must be boolean");
		return node.booleanValue();
	}

	private static int positiveInt(JsonNode node, String label) {
		long value = positiveLong(node, label);
		require(value <= Integer.MAX_VALUE, label + " is too large");
		return (int) value;
	}

	private static int nonnegativeInt(JsonNode node, String label) {
		long value = nonnegativeLong(node, label);
		require(value <= Integer.MAX_VALUE, label + " is too large");
		return (int) value;
	}

	private static long positiveLong(JsonNode node, String label) {
		long value = nonnegativeLong(node, label);
		require(value > 0, label + " must be positive");
		return value;
	}

	private static long nonnegativeLong(JsonNode node, String label) {
		require(node != null && node.isIntegralNumber() && node.canConvertToLong(),
				label + " must be an integer");
		long value = node.longValue();
		require(value >= 0, label + " must be non-negative");
		return value;
	}

	private static BigDecimal money(JsonNode root, String key, boolean allowZero) {
		JsonNode node = root.get(key);
		require(node != null && node.isNumber(), key + " must be numeric");
		BigDecimal value = node.decimalValue();
		require(value.scale() <= 9 && (allowZero ? value.signum() >= 0 : value.signum() > 0),
				key + " is not a valid USD amount");
		return value.stripTrailingZeros();
	}

	private static BigDecimal nullableMoney(JsonNode root, String key) {
		return root.get(key).isNull() ? null : money(root, key, true);
	}

	private static Instant instant(String value, String label) {
		try { return Instant.parse(value); }
		catch (RuntimeException failure) { throw new ProtocolFailure(label + " is invalid"); }
	}

	private static <E extends Enum<E>> E enumValue(Class<E> type, JsonNode node, String label) {
		require(node != null && node.isTextual(), label + " must be text");
		try { return Enum.valueOf(type, node.textValue()); }
		catch (RuntimeException failure) { throw new ProtocolFailure(label + " is invalid"); }
	}

	private static String sha(String value, String label) {
		require(fullSha(value), label + " must be a full SHA");
		return value;
	}

	private static boolean fullSha(String value) {
		return value != null && value.matches("[0-9a-f]{40}");
	}

	private static String digest(String value, String label) {
		require(value != null && value.matches("[0-9a-f]{64}"), label + " is invalid");
		return value;
	}

	private static String nullableDigest(JsonNode root, String key) {
		return root.get(key).isNull() ? null : digest(text(root, key), key);
	}

	private static String nullableToken(JsonNode root, String key) {
		return root.get(key).isNull() ? null : token(text(root, key), key, 128);
	}

	private static String nullableBounded(JsonNode root, String key, int cap) {
		String value = nullableText(root, key);
		if (value == null) return null;
		require(!value.isBlank() && value.length() <= cap, key + " is invalid");
		return value;
	}

	private static String credentialRef(String value, String expected) {
		require(expected.equals(value), "credential reference must be " + expected);
		return value;
	}

	private static String token(String value, String label, int cap) {
		require(value != null && value.matches("[A-Za-z0-9._:-]{1," + cap + "}"),
				label + " is invalid");
		return value;
	}

	private static String unix(Path path) { return path.toString().replace('\\', '/'); }
	private static void require(boolean condition, String message) {
		if (!condition) throw new ProtocolFailure(message);
	}

	enum Phase { PILOT, FULL }
	enum AttemptKind { PRIMARY, RETRY }
	enum Operation { SEARCH, BASIC_EXTRACT, ADVANCED_EXTRACT, FLASH, MAP_EXTRACT }
	static Set<Operation> legacyOperations() { return Set.of(Operation.SEARCH, Operation.BASIC_EXTRACT,
			Operation.ADVANCED_EXTRACT, Operation.FLASH); }

	record ParsedRecord(Path path, String relativePath, String executionId, String specRef,
			Authority authority) { }

	record CaseInput(String reportCaseId, String providerPlaceId, Target target,
			String branchName) {
		CaseInput {
			reportCaseId = token(reportCaseId, "reportCaseId", 96);
			providerPlaceId = token(providerPlaceId, "providerPlaceId", 32);
			Objects.requireNonNull(target);
			if (branchName != null) require(!branchName.isBlank() && branchName.length() <= 512,
					"branchName is invalid");
		}
	}

	record Corpus(Path path, Phase phase, List<CaseInput> cases, String digest) {
		Corpus { cases = List.copyOf(cases); }
		Set<String> providerPlaceIds() {
			return cases.stream().map(CaseInput::providerPlaceId)
					.collect(java.util.stream.Collectors.toUnmodifiableSet());
		}
	}

	record OperationBinding(String provider, String operation, String identity, URI endpoint,
			Duration timeout, BigDecimal maximumUsdPerCall) {
		OperationBinding {
			provider = token(provider, "provider", 32);
			operation = token(operation, "operation", 64);
			identity = token(identity, "identity", 128);
			Objects.requireNonNull(endpoint);
			require("https".equals(endpoint.getScheme()) && endpoint.getHost() != null
					&& endpoint.getRawUserInfo() == null && endpoint.getRawQuery() == null
					&& endpoint.getRawFragment() == null,
					"operation endpoint must be canonical HTTPS");
			Objects.requireNonNull(timeout);
			require(!timeout.isZero() && !timeout.isNegative()
					&& timeout.compareTo(Duration.ofMinutes(10)) <= 0,
					"operation timeout is invalid");
			require(maximumUsdPerCall != null && maximumUsdPerCall.signum() > 0
					&& maximumUsdPerCall.scale() <= 9, "maximum operation cost is invalid");
			maximumUsdPerCall = maximumUsdPerCall.stripTrailingZeros();
		}
	}

	record Terms(boolean providerAuthorityConfirmed, boolean modelInputAllowed,
			boolean crossProviderCombinationAllowed, boolean retentionReviewed,
			boolean dataUseReviewed, boolean zdrReviewed,
			boolean chatReviewInputAndRetentionAllowed) {
		boolean allConfirmed() {
			return providerAuthorityConfirmed && modelInputAllowed
					&& crossProviderCombinationAllowed && retentionReviewed
					&& dataUseReviewed && zdrReviewed;
		}
	}

	record Pricing(Instant observedAt, Instant validUntil, String basisDigest,
			BigDecimal tavilyUsdPerCredit, BigDecimal flashInputUsdPerMillionTokens,
			BigDecimal flashOutputUsdPerMillionTokens) { }

	record BaselineBinding(String contentDigest, String producerExecutionId,
			String producerImplementationRef, String artifactDigest, String corpusDigest,
			String profileVersion, String pricingBasisDigest, BigDecimal costUsd) {
		boolean matches(ResearchBaseline value) {
			return contentDigest.equals(value.contentDigest())
					&& producerExecutionId.equals(value.producerExecutionId())
					&& producerImplementationRef.equals(value.producerImplementationRef())
					&& artifactDigest.equals(value.artifactDigest())
					&& corpusDigest.equals(value.corpusDigest())
					&& profileVersion.equals(value.profileVersion())
					&& pricingBasisDigest.equals(value.pricingBasisDigest())
					&& costUsd.compareTo(value.costUsd()) == 0;
		}
	}

	record ResearchBaseline(Path path, String producerExecutionId,
			String producerImplementationRef, String artifactDigest, String corpusDigest,
			String profileVersion, String pricingBasisDigest, BigDecimal costUsd,
			String contentDigest) { }
	record BaselineProducerRecord(String approvalCommit) { }
	record RetryPredecessor(String executionId, AttemptKind attemptKind, String reportDigest,
			String costKind, BigDecimal chargedUsd, BigDecimal knownActualLowerBoundUsd,
			BigDecimal primarySpendUsd, BigDecimal retrySpendUsd, String approvalCommit) { }
	record ReviewPolicy(boolean enabled, int sampleCap, long byteCap, Duration lifetime) { }
	record CleanupReceipt(String pilotExecutionId, String bundleDigest, boolean sealed,
			boolean reviewComplete, Instant cleanedAt, String contentDigest) { }

	record Authority(Phase phase, AttemptKind attemptKind, String reviewedImplementationRef,
			String runnerSourceDigest, String artifactDigest, String corpusDigest, int caseCount,
			Map<Operation, OperationBinding> operations, String tavilyCredentialRef,
			String geminiCredentialRef, Terms terms, Pricing pricing,
			BigDecimal attemptBudgetUsd, BigDecimal availableCreditsUsd, int callCap,
			Duration operationalTimeout, String predecessorExecutionId, BigDecimal priorSpendUsd,
			BigDecimal priorSpendUpperBoundUsd, BaselineBinding researchBaseline,
			ReviewPolicy evidenceReview, String pilotReportDigest,
			String pilotApprovalReference, String pilotReviewCleanupDigest, boolean mapFirst) {
		Authority(Phase phase, AttemptKind attemptKind, String reviewedImplementationRef,
				String runnerSourceDigest, String artifactDigest, String corpusDigest, int caseCount,
				Map<Operation, OperationBinding> operations, String tavilyCredentialRef,
				String geminiCredentialRef, Terms terms, Pricing pricing,
				BigDecimal attemptBudgetUsd, BigDecimal availableCreditsUsd, int callCap,
				Duration operationalTimeout, String predecessorExecutionId, BigDecimal priorSpendUsd,
				BigDecimal priorSpendUpperBoundUsd, BaselineBinding researchBaseline,
				ReviewPolicy evidenceReview, String pilotReportDigest,
				String pilotApprovalReference, String pilotReviewCleanupDigest) {
			this(phase, attemptKind, reviewedImplementationRef, runnerSourceDigest, artifactDigest,
					corpusDigest, caseCount, operations, tavilyCredentialRef, geminiCredentialRef, terms,
					pricing, attemptBudgetUsd, availableCreditsUsd, callCap, operationalTimeout,
					predecessorExecutionId, priorSpendUsd, priorSpendUpperBoundUsd, researchBaseline,
					evidenceReview, pilotReportDigest, pilotApprovalReference, pilotReviewCleanupDigest, false);
		}
		Authority {
			operations = Map.copyOf(operations);
			require(operations.keySet().equals(mapFirst && operations.containsKey(Operation.MAP_EXTRACT)
					? Set.of(Operation.values()) : legacyOperations()),
					"operation bindings are incomplete");
		}
		BigDecimal requiredMaximumUsd() {
			BigDecimal perCase = operations.get(Operation.SEARCH).maximumUsdPerCall()
					.add(operations.get(Operation.BASIC_EXTRACT).maximumUsdPerCall())
					.add(operations.get(Operation.ADVANCED_EXTRACT).maximumUsdPerCall()
							.multiply(BigDecimal.valueOf(mapFirst && !repair() ? 4 : 3)))
					.add(repair() ? operations.get(Operation.MAP_EXTRACT).maximumUsdPerCall() : BigDecimal.ZERO)
					.add(operations.get(Operation.FLASH).maximumUsdPerCall()
							.multiply(BigDecimal.valueOf(mapFirst ? 9 : 5)));
			return ceilUsd(perCase.multiply(BigDecimal.valueOf(caseCount)));
		}
		int requiredCallCap() { return Math.multiplyExact(caseCount, mapFirst ? 15 : MAX_CALLS_PER_CASE); }
		boolean repair() { return operations.containsKey(Operation.MAP_EXTRACT); }
	}

	static String featureSlug(String relativePath) {
		if (relativePath.startsWith("docs/executions/" + MAP_REPAIR_FEATURE_SLUG + "/")) return MAP_REPAIR_FEATURE_SLUG;
		if (relativePath.startsWith("docs/executions/" + MAP_FIRST_FEATURE_SLUG + "/")) return MAP_FIRST_FEATURE_SLUG;
		if (relativePath.startsWith("docs/executions/" + SUCCESSOR_FEATURE_SLUG + "/")) return SUCCESSOR_FEATURE_SLUG;
		return FEATURE_SLUG;
	}

	static final class ProtocolFailure extends RuntimeException {
		ProtocolFailure(String message) { super(message, null, false, false); }
	}
}
