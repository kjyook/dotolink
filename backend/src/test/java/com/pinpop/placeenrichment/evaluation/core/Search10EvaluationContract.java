package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure, test-classpath-only Search10 target and selection contract.
 *
 * <p>This class intentionally owns only deterministic acquisition state, exact identity evidence,
 * and coarse field signals. It does not decide whether natural-language claims are true.
 */
public final class Search10EvaluationContract {
	private static final Set<String> GENERIC_TITLE_SUFFIXES = Set.of(
			"menu", "price", "review", "hours", "parking", "official",
			"home", "homepage", "main", "website", "at", "in", "and", "the",
			"메뉴", "가격", "후기", "평점", "별점", "장점", "단점", "영업시간", "주차", "공식");
	private static final Pattern BARE_OTHER_STORE_TITLE = Pattern.compile(
			"(?iu)^(?:(?:[\\p{L}\\p{N}]+\\s+){1,2}"
					+ "(?:cafe|coffee|restaurant|bakery|museum|shop|store|카페|식당|베이커리|빵집|음식점)"
					+ "|[가-힣]{2,30}(?:카페|식당|베이커리|빵집|음식점))"
					+ "(?:\\s+[\\p{L}\\p{N}]{1,40})?"
					+ "(?:\\s+(?:menu|price|review|hours|parking|메뉴|가격|후기|영업시간|주차))?$");
	private static final Pattern BARE_KOREAN_STORE_BRANCH_TITLE = Pattern.compile(
			"(?u)^[\\p{L}\\p{N}]{2,40}(?:\\s+[\\p{L}\\p{N}]{1,40}){0,2}"
					+ "\\s+[가-힣0-9]{1,40}점$");
	private static final Pattern KOREAN_BODY_BRANCH = Pattern.compile(
			"^([가-힣][가-힣0-9]{0,28}점|[0-9]{1,28}호점)(?:에서|으로|은|는|이|가|을|를|에|도|과|와|의|로|입니다)?$");
	private static final String KOREAN_BRANCH_PARTICLE =
			"(?:에서|으로|은|는|이|가|을|를|에|도|과|와|의|로|입니다)";
	private static final Pattern KOREAN_SECOND_BRANCH_TOKEN = Pattern.compile(
			"^\\s+([가-힣][가-힣0-9]{0,38}점|[0-9]{1,37}호점)" + KOREAN_BRANCH_PARTICLE
					+ "?(?![\\p{L}\\p{N}])");

	public static final String RESPONSE_GATE_VERSION = "search10-response-gate.v1";
	public static final String REQUEST_PROFILE_VERSION = "search10-request-profile.v2";
	public static final String TARGET_POLICY_VERSION = "search10-name-branch-target.v4";
	public static final String SELECTION_POLICY_VERSION = "search10-select3.v2";
	public static final int SEARCH_RESULT_CAP = 10;
	public static final int SELECTED_SOURCE_CAP = 3;
	public static final int SEARCH_RESPONSE_BODY_CAP = 32 * 1_024 * 1_024;

	private static final Pattern PRICE_PATTERN = Pattern.compile(
			"(?iu)(?:(?:₩|krw|usd|\\$)\\s*\\d[\\d,.]*|"
					+ "\\d[\\d,.]*\\s*(?:원|krw|usd|달러|\\$))");
	private static final Pattern TIME_PATTERN = Pattern.compile(
			"(?iu)(?<!\\d)(?:(?:[01]?\\d|2[0-3]):[0-5]\\d|"
					+ "(?:[01]?\\d|2[0-3])시(?:\\s*[0-5]?\\d)?)(?!\\d)");
	private static final Set<String> TRACKING_QUERY_KEYS = Set.of("fbclid", "gclid");

	private Search10EvaluationContract() {
	}

	public enum SearchAcquisitionOutcome {
		SEARCH_SUCCEEDED("search_succeeded"),
		SEARCH_FAILED("search_failed"),
		SEARCH_RESPONSE_TOO_LARGE("search_response_too_large");

		private final String code;

		SearchAcquisitionOutcome(String code) { this.code = code; }

		public String code() { return this.code; }
	}

	public enum SearchFailureReason {
		TIMEOUT,
		RATE_LIMIT,
		SERVER_ERROR,
		MALFORMED_RESPONSE,
		PROVIDER_ERROR
	}

	public enum TargetSelectionOutcome {
		NOT_RUN("not_run"),
		NAME_MATCHED("name_matched"),
		WRONG_TARGET("wrong_target"),
		NO_NAME_MATCH("no_name_match");

		private final String code;

		TargetSelectionOutcome(String code) { this.code = code; }

		public String code() { return this.code; }
	}

	public enum SourceSelectionOutcome {
		NOT_RUN("not_run"),
		SELECTED("selected"),
		NO_SELECTED_SOURCE("no_selected_source");

		private final String code;

		SourceSelectionOutcome(String code) { this.code = code; }

		public String code() { return this.code; }
	}

	public enum SourceAcquisitionOutcome {
		FETCH_FAILED("fetch_failed"),
		CONTENT_INVALID("content_invalid"),
		SEARCH_ONLY_USABLE("search_only_usable"),
		EXTRACT_USABLE("extract_usable");

		private final String code;

		SourceAcquisitionOutcome(String code) { this.code = code; }

		public String code() { return this.code; }

		public boolean usable() {
			return this == SEARCH_ONLY_USABLE || this == EXTRACT_USABLE;
		}
	}

	public enum SourceCoverage {
		FULL,
		PARTIAL,
		UNKNOWN,
		BLOCKED
	}

	public enum CandidateExtractionOutcome {
		NOT_RUN("not_run"),
		STRUCTURE_FAILED("structure_failed"),
		INCOMPLETE("incomplete"),
		USABLE("usable");

		private final String code;

		CandidateExtractionOutcome(String code) { this.code = code; }

		public String code() { return this.code; }
	}

	public enum CaseTerminal {
		RUNNING,
		SAFE_STOP,
		SEARCH_FAILED,
		SEARCH_RESPONSE_TOO_LARGE,
		FETCH_FAILED,
		CONTENT_INVALID,
		STRUCTURE_FAILED,
		INCOMPLETE,
		USABLE,
		DISPATCH_BLOCKED,
		DEADLINE_EXCEEDED
	}

	public enum PageKind { DETAIL, LIST, UNKNOWN }

	public enum SourceTier {
		OFFICIAL_STORE(0),
		BRAND(1),
		RESERVATION(2),
		ORDERING(3),
		EDITORIAL(4),
		OTHER(5);

		private final int rank;

		SourceTier(int rank) { this.rank = rank; }

		int rank() { return this.rank; }
	}

	public enum ExclusionReason {
		LIST_PAGE,
		EXPLICIT_OTHER_TARGET,
		NAME_MISMATCH,
		ADDRESS_MISMATCH,
		NOT_SELECTABLE,
		DUPLICATE_URL,
		DUPLICATE_BODY,
		ADDITIONAL_SOURCE_NOT_NEEDED,
		CAP_REACHED
	}

	public enum BranchRelation {
		TARGET_BRANCH_UNSPECIFIED,
		TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN,
		SAME_BRANCH,
		SAME_ADDRESS,
		ADDRESS_MISMATCH_REFERENCE,
		BRANCH_UNSPECIFIED_REFERENCE,
		OTHER_BRANCH_REFERENCE;

		public boolean targetFactEligible() {
			return this == TARGET_BRANCH_UNSPECIFIED
					|| this == TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN
					|| this == SAME_BRANCH || this == SAME_ADDRESS
					|| this == BRANCH_UNSPECIFIED_REFERENCE;
		}
	}

	public record TargetProfile(Target target, String branchName) {
		public TargetProfile {
			Objects.requireNonNull(target, "target");
			branchName = optionalText(branchName, "branchName", 512);
			if (branchName != null) {
				require(containsExactPhrase(target.name(), branchName)
						|| normalizeIdentity(target.name()).endsWith(normalizeIdentity(branchName)),
						"target full name must contain its branch name");
				require(!withoutBranch(target.name(), branchName).isBlank(),
						"target base name is required");
			}
		}

		public String baseName() {
			return branchName == null ? target.name() : withoutBranch(target.name(), branchName);
		}

		@Override
		public String toString() {
			return "TargetProfile[target=<redacted>, branch="
					+ (this.branchName == null ? "absent" : "present") + "]";
		}
	}

	/** Optional explicit identity parsed from provider metadata or an unambiguous title. */
	public record ExplicitIdentity(String fullName, String branchName, String address) {
		public ExplicitIdentity {
			fullName = optionalText(fullName, "identity.fullName", 512);
			branchName = optionalText(branchName, "identity.branchName", 512);
			address = optionalText(address, "identity.address", 1_024);
		}

		public static ExplicitIdentity none() {
			return new ExplicitIdentity(null, null, null);
		}

		@Override
		public String toString() {
			return "ExplicitIdentity[<redacted>]";
		}
	}

	public record SearchSource(SourceDocument document, PageKind pageKind, SourceTier tier,
			SourceCoverage searchCoverage, ExplicitIdentity explicitIdentity,
			Map<String, String> providerMetadata, Search10SelectionFallback.Proof selectionProof) {
		public SearchSource(SourceDocument document, PageKind pageKind, SourceTier tier,
				SourceCoverage searchCoverage, ExplicitIdentity explicitIdentity,
				Map<String, String> providerMetadata) {
			this(document, pageKind, tier, searchCoverage, explicitIdentity, providerMetadata, null);
		}

		public SearchSource(SourceDocument document, PageKind pageKind, SourceTier tier,
				SourceCoverage searchCoverage, ExplicitIdentity explicitIdentity) {
			this(document, pageKind, tier, searchCoverage, explicitIdentity, Map.of());
		}

		public SearchSource {
			Objects.requireNonNull(document, "document");
			Objects.requireNonNull(pageKind, "pageKind");
			Objects.requireNonNull(tier, "tier");
			Objects.requireNonNull(searchCoverage, "searchCoverage");
			explicitIdentity = explicitIdentity == null
					? ExplicitIdentity.none() : explicitIdentity;
			providerMetadata = Map.copyOf(Objects.requireNonNull(providerMetadata,
					"providerMetadata"));
			require(providerMetadata.size() <= 32, "provider metadata entry cap exceeded");
			for (Map.Entry<String, String> entry : providerMetadata.entrySet()) {
				token(entry.getKey(), "provider metadata key", 96);
				bounded(entry.getValue(), "provider metadata value", 4_096, false);
			}
			require(document.providerOrder() < SEARCH_RESULT_CAP,
					"provider order exceeds Search10 cap");
			String sourceText = document.searchableText();
			if (explicitIdentity.fullName() != null)
				require(containsExactPhrase(sourceText, explicitIdentity.fullName())
						|| containsInflectedKoreanBranch(sourceText,
								explicitIdentity.fullName()),
						"explicit identity must be observable in the Search source");
			if (explicitIdentity.branchName() != null)
				require(containsExactPhrase(sourceText, explicitIdentity.branchName())
						|| containsInflectedKoreanBranch(sourceText, explicitIdentity.branchName())
						|| (explicitIdentity.branchName().endsWith("점")
								&& normalizeIdentity(sourceText).contains(normalizeIdentity(explicitIdentity.branchName())))
						|| (explicitIdentity.fullName() != null
								&& normalizeIdentity(explicitIdentity.fullName()).endsWith(
										normalizeIdentity(explicitIdentity.branchName()))),
						"explicit branch must be observable in the Search source");
			if (explicitIdentity.address() != null)
				require(containsExactPhrase(sourceText, explicitIdentity.address()),
						"explicit address must be observable in the Search source");
		}

		public Set<Field> fieldSignals() {
			return mechanicalFieldSignals(this.document.searchableText());
		}

		public boolean searchCanSeedFacts() {
			return !fieldSignals().isEmpty()
					&& !isBoilerplateOnly(this.document.searchableText());
		}

		public boolean selectable() {
			if (this.selectionProof != null) return true;
			return this.pageKind != PageKind.LIST
					&& !isBoilerplateOnly(this.document.searchableText())
					&& (this.pageKind == PageKind.DETAIL || this.searchCanSeedFacts()
							|| this.tier == SourceTier.OFFICIAL_STORE
							|| this.tier == SourceTier.BRAND
							|| this.tier == SourceTier.RESERVATION
							|| this.tier == SourceTier.ORDERING);
		}

		@Override
		public String toString() {
			return "SearchSource[sourceId=" + this.document.sourceId() + ", pageKind="
					+ this.pageKind + ", tier=" + this.tier + ", metadata=<redacted:"
					+ this.providerMetadata.size() + ">, content=<redacted>]";
		}
	}


	public record SearchAcquisition(SearchAcquisitionOutcome outcome,
			List<SearchSource> sources, SearchFailureReason failureReason, int responseBytes) {
		public SearchAcquisition {
			Objects.requireNonNull(outcome, "outcome");
			sources = List.copyOf(Objects.requireNonNull(sources, "sources"));
			require(responseBytes >= 0, "responseBytes must be non-negative");
			if (outcome == SearchAcquisitionOutcome.SEARCH_SUCCEEDED) {
				require(failureReason == null, "successful Search cannot have a failure reason");
				require(sources.size() <= SEARCH_RESULT_CAP, "Search result cap exceeded");
				require(responseBytes <= SEARCH_RESPONSE_BODY_CAP,
						"successful Search response exceeds its cap");
				Set<String> sourceIds = new HashSet<>();
				Set<Integer> providerOrders = new HashSet<>();
				for (SearchSource source : sources) {
					require(sourceIds.add(source.document().sourceId()),
							"Search source IDs must be unique");
					require(providerOrders.add(source.document().providerOrder()),
							"Search provider orders must be unique");
				}
			}
			else {
				require(sources.isEmpty(), "failed Search cannot expose parsed sources");
				require((outcome == SearchAcquisitionOutcome.SEARCH_FAILED)
						== (failureReason != null), "Search failure reason is inconsistent");
			}
		}

		public static SearchAcquisition failed(SearchFailureReason reason) {
			return new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_FAILED,
					List.of(), Objects.requireNonNull(reason, "reason"), 0);
		}

		public boolean downstreamAllowed() {
			return this.outcome == SearchAcquisitionOutcome.SEARCH_SUCCEEDED;
		}
	}

	@FunctionalInterface
	public interface SearchBodyParser {
		List<SearchSource> parse(byte[] body) throws Exception;
	}

	/** Fixed Search request options for the later runner; no runtime defaults are implied. */
	public static Map<String, Object> searchRequest(TargetProfile target) {
		Objects.requireNonNull(target, "target");
		String address = target.target().roadAddress() != null
				? target.target().roadAddress() : target.target().lotAddress();
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("query", target.target().name() + " " + address
				+ " 메뉴 가격 주차 영업시간 대표 메뉴 특징 방문 후기");
		body.put("search_depth", "basic");
		body.put("max_results", SEARCH_RESULT_CAP);
		body.put("include_raw_content", "markdown");
		body.put("include_usage", true);
		body.put("include_published_date", true);
		body.put("include_answer", false);
		body.put("include_images", false);
		return Map.copyOf(body);
	}

	/** Reads decompressed bytes to the hard cap before allowing JSON parsing. */
	public static final class SearchResponseGate {
		public SearchAcquisition parse(InputStream decompressedBody, SearchBodyParser parser) {
			Objects.requireNonNull(decompressedBody, "decompressedBody");
			Objects.requireNonNull(parser, "parser");
			byte[] bytes;
			try {
				bytes = decompressedBody.readNBytes(SEARCH_RESPONSE_BODY_CAP + 1);
			}
			catch (IOException failure) {
				return SearchAcquisition.failed(SearchFailureReason.PROVIDER_ERROR);
			}
			if (bytes.length > SEARCH_RESPONSE_BODY_CAP) {
				return new SearchAcquisition(
						SearchAcquisitionOutcome.SEARCH_RESPONSE_TOO_LARGE,
						List.of(), null, bytes.length);
			}
			try {
				List<SearchSource> sources = List.copyOf(parser.parse(bytes));
				if (sources.size() > SEARCH_RESULT_CAP) {
					return SearchAcquisition.failed(SearchFailureReason.MALFORMED_RESPONSE);
				}
				return new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
						sources, null, bytes.length);
			}
			catch (Exception invalid) {
				return SearchAcquisition.failed(SearchFailureReason.MALFORMED_RESPONSE);
			}
		}
	}

	public record ExcludedSource(String sourceId, ExclusionReason reason) {
		public ExcludedSource {
			sourceId = token(sourceId, "sourceId", 96);
			Objects.requireNonNull(reason, "reason");
		}
	}

	public record TargetSelection(TargetSelectionOutcome outcome,
			List<SearchSource> exactCandidates, List<ExcludedSource> excluded) {
		public TargetSelection {
			Objects.requireNonNull(outcome, "outcome");
			exactCandidates = List.copyOf(Objects.requireNonNull(exactCandidates,
					"exactCandidates"));
			excluded = List.copyOf(Objects.requireNonNull(excluded, "excluded"));
			require((outcome == TargetSelectionOutcome.NAME_MATCHED)
					== !exactCandidates.isEmpty(), "target outcome and candidates disagree");
		}
	}

	public static final class ExactTargetSelector {
		public TargetSelection identify(TargetProfile target, List<SearchSource> sources) {
			Objects.requireNonNull(target, "target");
			require(sources != null && sources.size() <= SEARCH_RESULT_CAP,
					"Search result cap exceeded");
			List<SearchSource> exact = new ArrayList<>();
			List<ExcludedSource> excluded = new ArrayList<>();
			int considered = 0;
			int explicitOther = 0;
			for (SearchSource source : sources) {
				if (source.pageKind() == PageKind.LIST) {
					excluded.add(new ExcludedSource(source.document().sourceId(),
							ExclusionReason.LIST_PAGE));
					continue;
				}
				considered++;
				String text = source.document().searchableText();
				boolean different = explicitlyDifferent(target, source.explicitIdentity());
				if (different) {
					explicitOther++;
					excluded.add(new ExcludedSource(source.document().sourceId(),
							ExclusionReason.EXPLICIT_OTHER_TARGET));
					continue;
				}
				if (containsBaseName(text, target.baseName())) {
					if (branchRelation(target, source) == BranchRelation.ADDRESS_MISMATCH_REFERENCE) {
						excluded.add(new ExcludedSource(source.document().sourceId(), ExclusionReason.ADDRESS_MISMATCH));
						continue;
					}
					exact.add(source);
					continue;
				}
				excluded.add(new ExcludedSource(source.document().sourceId(),
						ExclusionReason.NAME_MISMATCH));
			}
			if (!exact.isEmpty()) {
				return new TargetSelection(TargetSelectionOutcome.NAME_MATCHED,
						exact, excluded);
			}
			TargetSelectionOutcome outcome = considered > 0 && explicitOther == considered
					? TargetSelectionOutcome.WRONG_TARGET
					: TargetSelectionOutcome.NO_NAME_MATCH;
			return new TargetSelection(outcome, List.of(), excluded);
		}
	}

	public record SourceSelection(SourceSelectionOutcome outcome,
			List<SearchSource> selected, List<ExcludedSource> excluded) {
		public SourceSelection {
			Objects.requireNonNull(outcome, "outcome");
			selected = List.copyOf(Objects.requireNonNull(selected, "selected"));
			excluded = List.copyOf(Objects.requireNonNull(excluded, "excluded"));
			require(selected.size() <= SELECTED_SOURCE_CAP, "Select3 cap exceeded");
			require((outcome == SourceSelectionOutcome.SELECTED) == !selected.isEmpty(),
					"source selection outcome and result disagree");
		}
	}

	public static final class SourceSelector {
		public SourceSelection select(TargetProfile target, TargetSelection targetSelection) {
			Objects.requireNonNull(target, "target");
			Objects.requireNonNull(targetSelection, "targetSelection");
			require(targetSelection.outcome() == TargetSelectionOutcome.NAME_MATCHED,
					"Select3 requires name-matched candidates");
			List<SearchSource> ranked = targetSelection.exactCandidates().stream()
					.sorted(Comparator.comparingInt((SearchSource source) ->
							branchRelation(target, source).targetFactEligible() ? 0 : 1)
							.thenComparing(baseComparator(target.target().observedAt()))).toList();
			List<ExcludedSource> excluded = new ArrayList<>();
			List<SearchSource> unique = new ArrayList<>();
			Set<String> urls = new HashSet<>();
			Set<String> bodies = new HashSet<>();
			for (SearchSource source : ranked) {
				if (!source.selectable()) {
					excluded.add(new ExcludedSource(source.document().sourceId(),
							ExclusionReason.NOT_SELECTABLE));
					continue;
				}
				String url = canonicalUrl(source.document().url());
				String body = bodyDigest(source.document());
				if (!urls.add(url)) {
					excluded.add(new ExcludedSource(source.document().sourceId(),
							ExclusionReason.DUPLICATE_URL));
					continue;
				}
				if (body != null && !bodies.add(body)) {
					urls.remove(url);
					excluded.add(new ExcludedSource(source.document().sourceId(),
							ExclusionReason.DUPLICATE_BODY));
					continue;
				}
				unique.add(source);
			}

			List<SearchSource> selected = new ArrayList<>();
			Set<String> seenHosts = new LinkedHashSet<>();
			Set<Field> covered = EnumSet.noneOf(Field.class);
			List<SearchSource> remaining = new ArrayList<>(unique);
			while (selected.size() < SELECTED_SOURCE_CAP
					&& covered.size() < Field.values().length) {
				List<SearchSource> eligible = remaining.stream()
						.sorted(dynamicComparator(target.target().observedAt(), seenHosts)).toList();
				SearchSource next = eligible.stream()
						.filter(source -> branchRelation(target, source).targetFactEligible())
						.filter(source -> selected.isEmpty() || addsCoverage(source, covered))
						.findFirst().orElse(null);
				if (next == null) next = eligible.stream()
						.filter(source -> !branchRelation(target, source).targetFactEligible())
						.filter(source -> selected.isEmpty() || addsCoverage(source, covered))
						.findFirst().orElse(null);
				if (next == null) next = eligible.stream()
						.filter(source -> branchRelation(target, source).targetFactEligible())
						.findFirst().orElse(null);
				if (next == null) break;
				remaining.remove(next);
				selected.add(next);
				seenHosts.add(normalizedHost(next.document().url()));
				covered.addAll(next.fieldSignals());
			}
			ExclusionReason remainingReason = selected.size() >= SELECTED_SOURCE_CAP
					? ExclusionReason.CAP_REACHED : ExclusionReason.ADDITIONAL_SOURCE_NOT_NEEDED;
			remaining.forEach(source -> excluded.add(new ExcludedSource(
						source.document().sourceId(), remainingReason)));
			return new SourceSelection(selected.isEmpty()
					? SourceSelectionOutcome.NO_SELECTED_SOURCE
					: SourceSelectionOutcome.SELECTED, selected, excluded);
		}

		private static boolean addsCoverage(SearchSource source, Set<Field> covered) {
			return source.fieldSignals().stream().anyMatch(field -> !covered.contains(field));
		}
	}

	public record ProviderCallPlan(int extractUrlCalls, int flashCalls, int judgeCalls) {
		public ProviderCallPlan {
			require(extractUrlCalls >= 0 && extractUrlCalls <= SELECTED_SOURCE_CAP,
					"extract URL call plan is outside its cap");
			require(flashCalls >= 0 && flashCalls <= 1, "Flash call plan is outside its cap");
			require(judgeCalls >= 0 && judgeCalls <= 1, "Judge call plan is outside its cap");
		}

		public static ProviderCallPlan none() { return new ProviderCallPlan(0, 0, 0); }
	}

	public record SourceState(String sourceId, SourceAcquisitionOutcome outcome,
			SourceCoverage coverage, String reason) {
		public SourceState {
			sourceId = token(sourceId, "sourceId", 96);
			Objects.requireNonNull(outcome, "outcome");
			Objects.requireNonNull(coverage, "coverage");
			reason = reason == null ? null : token(reason, "reason", 96);
		}
	}

	public record CaseState(SearchAcquisitionOutcome search,
			TargetSelectionOutcome targetSelection,
			SourceSelectionOutcome sourceSelection,
			Set<String> selectedSourceIds,
			Map<String, SourceState> sourceAcquisitions,
			CandidateExtractionOutcome candidateExtraction,
			CaseTerminal terminal,
			String terminalReason) {
		public CaseState {
			Objects.requireNonNull(search, "search");
			Objects.requireNonNull(targetSelection, "targetSelection");
			Objects.requireNonNull(sourceSelection, "sourceSelection");
			selectedSourceIds = Set.copyOf(Objects.requireNonNull(selectedSourceIds,
					"selectedSourceIds"));
			require(selectedSourceIds.size() <= SELECTED_SOURCE_CAP,
					"selected source IDs exceed Select3");
			require((sourceSelection == SourceSelectionOutcome.SELECTED)
					== !selectedSourceIds.isEmpty(),
					"source selection and selected IDs disagree");
			Objects.requireNonNull(sourceAcquisitions, "sourceAcquisitions");
			Map<String, SourceState> copy = new LinkedHashMap<>();
			for (Map.Entry<String, SourceState> entry : sourceAcquisitions.entrySet()) {
				require(entry.getKey().equals(entry.getValue().sourceId()),
						"source state key and source ID disagree");
				require(copy.put(entry.getKey(), entry.getValue()) == null,
						"source state IDs must be unique");
			}
			sourceAcquisitions = Map.copyOf(copy);
			Objects.requireNonNull(candidateExtraction, "candidateExtraction");
			Objects.requireNonNull(terminal, "terminal");
			terminalReason = terminalReason == null ? null
					: token(terminalReason, "terminalReason", 96);
		}

		public CaseState withSourceAcquisitions(List<SourceState> states) {
			require(this.terminal == CaseTerminal.RUNNING
					&& this.sourceSelection == SourceSelectionOutcome.SELECTED,
					"source acquisitions require a selected running case");
			Map<String, SourceState> byId = new LinkedHashMap<>();
			for (SourceState state : states) {
				require(byId.put(state.sourceId(), state) == null,
						"source acquisition IDs must be unique");
			}
			require(!byId.isEmpty(), "selected case requires source acquisitions");
			require(byId.keySet().equals(this.selectedSourceIds),
					"every selected source requires exactly one acquisition state");
			boolean usable = byId.values().stream().anyMatch(value -> value.outcome().usable());
			if (usable) {
				return new CaseState(this.search, this.targetSelection, this.sourceSelection,
						this.selectedSourceIds, byId, CandidateExtractionOutcome.NOT_RUN,
						CaseTerminal.RUNNING, null);
			}
			boolean allFetchFailed = byId.values().stream()
					.allMatch(value -> value.outcome() == SourceAcquisitionOutcome.FETCH_FAILED);
			return new CaseState(this.search, this.targetSelection, this.sourceSelection,
					this.selectedSourceIds, byId, CandidateExtractionOutcome.NOT_RUN,
					allFetchFailed ? CaseTerminal.FETCH_FAILED : CaseTerminal.CONTENT_INVALID,
					allFetchFailed ? "all_sources_fetch_failed" : "all_sources_content_invalid");
		}

		public CaseState withCandidate(CandidateExtractionOutcome outcome) {
			Objects.requireNonNull(outcome, "outcome");
			require(outcome != CandidateExtractionOutcome.NOT_RUN,
					"candidate outcome must be terminal");
			require(this.terminal == CaseTerminal.RUNNING
					&& this.sourceAcquisitions.values().stream()
							.anyMatch(value -> value.outcome().usable()),
					"candidate requires usable source evidence");
			CaseTerminal candidateTerminal = switch (outcome) {
				case STRUCTURE_FAILED -> CaseTerminal.STRUCTURE_FAILED;
				case INCOMPLETE -> CaseTerminal.INCOMPLETE;
				case USABLE -> CaseTerminal.USABLE;
				case NOT_RUN -> throw new IllegalArgumentException("candidate outcome not run");
			};
			return new CaseState(this.search, this.targetSelection, this.sourceSelection,
					this.selectedSourceIds, this.sourceAcquisitions, outcome,
					candidateTerminal, outcome.code());
		}
	}

	public record PipelinePlan(TargetSelection targetSelection, SourceSelection sourceSelection,
			CaseState state, ProviderCallPlan downstreamCalls,
			Search10SelectionFallback.Result selectionRecovery) {
		public PipelinePlan(TargetSelection targetSelection, SourceSelection sourceSelection,
				CaseState state, ProviderCallPlan downstreamCalls) {
			this(targetSelection, sourceSelection, state, downstreamCalls, null);
		}
		public PipelinePlan {
			Objects.requireNonNull(targetSelection, "targetSelection");
			Objects.requireNonNull(sourceSelection, "sourceSelection");
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(downstreamCalls, "downstreamCalls");
		}
	}

	public static final class Planner {
		private final ExactTargetSelector targetSelector = new ExactTargetSelector();
		private final SourceSelector sourceSelector = new SourceSelector();

		public PipelinePlan plan(TargetProfile target, SearchAcquisition search) {
			Objects.requireNonNull(target, "target");
			Objects.requireNonNull(search, "search");
			if (search.outcome() == SearchAcquisitionOutcome.SEARCH_FAILED) {
				return terminalPlan(search.outcome(), CaseTerminal.SEARCH_FAILED,
						"search_failed");
			}
			if (search.outcome() == SearchAcquisitionOutcome.SEARCH_RESPONSE_TOO_LARGE) {
				return terminalPlan(search.outcome(), CaseTerminal.SEARCH_RESPONSE_TOO_LARGE,
						"search_response_too_large");
			}
			TargetSelection targetSelection = this.targetSelector.identify(target,
					search.sources());
			if (targetSelection.outcome() != TargetSelectionOutcome.NAME_MATCHED) {
				CaseState state = new CaseState(search.outcome(), targetSelection.outcome(),
						SourceSelectionOutcome.NOT_RUN, Set.of(), Map.of(),
						CandidateExtractionOutcome.NOT_RUN, CaseTerminal.SAFE_STOP,
						targetSelection.outcome().code());
				return new PipelinePlan(targetSelection, notRunSelection(), state,
						ProviderCallPlan.none());
			}
			SourceSelection sourceSelection = this.sourceSelector.select(target, targetSelection);
			if (sourceSelection.outcome() == SourceSelectionOutcome.NO_SELECTED_SOURCE) {
				CaseState state = new CaseState(search.outcome(), targetSelection.outcome(),
						sourceSelection.outcome(), Set.of(), Map.of(),
						CandidateExtractionOutcome.NOT_RUN,
						CaseTerminal.SAFE_STOP, sourceSelection.outcome().code());
				return new PipelinePlan(targetSelection, sourceSelection, state,
						ProviderCallPlan.none());
			}
			Set<String> selectedIds = sourceSelection.selected().stream()
					.map(value -> value.document().sourceId())
					.collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
			CaseState state = new CaseState(search.outcome(), targetSelection.outcome(),
					sourceSelection.outcome(), selectedIds, Map.of(),
					CandidateExtractionOutcome.NOT_RUN,
					CaseTerminal.RUNNING, null);
			return new PipelinePlan(targetSelection, sourceSelection, state,
					new ProviderCallPlan(sourceSelection.selected().size(), 1, 1));
		}

		private static PipelinePlan terminalPlan(SearchAcquisitionOutcome search,
				CaseTerminal terminal, String reason) {
			CaseState state = new CaseState(search, TargetSelectionOutcome.NOT_RUN,
					SourceSelectionOutcome.NOT_RUN, Set.of(), Map.of(),
					CandidateExtractionOutcome.NOT_RUN, terminal, reason);
			return new PipelinePlan(notRunTarget(), notRunSelection(), state,
					ProviderCallPlan.none());
		}
	}

	public static Set<Field> mechanicalFieldSignals(String text) {
		Objects.requireNonNull(text, "text");
		String lower = Normalizer.normalize(text, Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		EnumSet<Field> fields = EnumSet.noneOf(Field.class);
		if (lower.contains("메뉴") || lower.contains("menu")) {
			fields.add(Field.MENU);
		}
		if (PRICE_PATTERN.matcher(lower).find()) {
			fields.add(Field.PRICE);
		}
		if (lower.contains("주차") || lower.contains("parking")) {
			fields.add(Field.PARKING);
		}
		if (lower.contains("영업시간") || lower.contains("영업 시간")
				|| lower.contains("business hours") || lower.contains("opening hours")
				|| TIME_PATTERN.matcher(lower).find()) {
			fields.add(Field.BUSINESS_HOURS);
		}
		if (lower.contains("특징") || lower.contains("후기")
				|| lower.contains("feature") || lower.contains("review")) {
			fields.add(Field.FEATURE_REVIEW);
		}
		return Set.copyOf(fields);
	}

	public static boolean isBoilerplateOnly(String text) {
		Objects.requireNonNull(text, "text");
		String lower = Normalizer.normalize(text, Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		boolean boilerplateMarker = List.of("login", "sign in", "terms", "privacy", "cookie",
				"로그인", "이용약관", "개인정보", "system:", "system message")
				.stream().anyMatch(lower::contains);
		if (!boilerplateMarker) {
			return false;
		}
		return !PRICE_PATTERN.matcher(lower).find() && !hasHoursPattern(lower);
	}

	public static boolean hasPricePattern(String value) {
		return value != null && PRICE_PATTERN.matcher(value).find();
	}

	public static boolean hasHoursPattern(String value) {
		if (value == null) {
			return false;
		}
		String lower = Normalizer.normalize(value, Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		return TIME_PATTERN.matcher(lower).find() || lower.contains("휴무")
				|| lower.contains("closed") || lower.contains("24시간")
				|| lower.contains("24 hours");
	}

	public static String canonicalUrl(URI input) {
		Objects.requireNonNull(input, "input");
		try {
			String query = input.getRawQuery();
			String retained = query == null ? null : java.util.Arrays.stream(query.split("&"))
					.filter(part -> {
						String key = part.contains("=")
								? part.substring(0, part.indexOf('=')) : part;
						String lower = key.toLowerCase(Locale.ROOT);
						return !lower.startsWith("utm_")
								&& !TRACKING_QUERY_KEYS.contains(lower);
					})
					.sorted().collect(java.util.stream.Collectors.joining("&"));
			if (retained != null && retained.isEmpty()) {
				retained = null;
			}
			String host = normalizedHost(input);
			String scheme = input.getScheme().toLowerCase(Locale.ROOT);
			int port = input.getPort();
			if (("http".equals(scheme) && port == 80)
					|| ("https".equals(scheme) && port == 443)) {
				port = -1;
			}
			String path = input.getRawPath() == null || input.getRawPath().isBlank()
					? "/" : input.getRawPath();
			while (path.length() > 1 && path.endsWith("/")) {
				path = path.substring(0, path.length() - 1);
			}
			return new URI(scheme, null, host, port, path, retained, null).toASCIIString();
		}
		catch (URISyntaxException invalid) {
			throw new IllegalArgumentException("cannot canonicalize Search10 URL", invalid);
		}
	}

	static boolean containsExactPhrase(String container, String expected) {
		String normalizedContainer = Normalizer.normalize(
				Objects.requireNonNull(container, "container"), Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		return exactPhrasePattern(expected).matcher(normalizedContainer).find();
	}

	public static boolean containsBaseName(String container, String baseName) {
		if (containsExactPhrase(container, baseName)) return true;
		String normalized = Normalizer.normalize(container, Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		String phrase = baseNamePhraseBody(baseName);
		if (phrase.isEmpty()) return false;
		if (Pattern.compile("(?<![\\p{L}\\p{N}])" + phrase
				+ "(?![\\p{L}\\p{N}])").matcher(normalized).find()) return true;
		return Pattern.compile("(?<![\\p{L}\\p{N}])" + phrase
				+ "[\\p{L}\\p{N}]{1,32}점" + KOREAN_BRANCH_PARTICLE
				+ "?(?![\\p{L}\\p{N}])")
				.matcher(normalized).find()
				|| Pattern.compile("(?<![\\p{L}\\p{N}])[가-힣0-9]{1,32}점\\s*"
						+ phrase + "(?![\\p{L}\\p{N}])").matcher(normalized).find();
	}

	private static boolean containsInflectedKoreanBranch(String container, String fullName) {
		if (!normalizeIdentity(fullName).endsWith("점")) return false;
		String normalized = Normalizer.normalize(container, Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		return Pattern.compile("(?<![\\p{L}\\p{N}])" + exactPhraseBody(fullName)
				+ KOREAN_BRANCH_PARTICLE + "(?![\\p{L}\\p{N}])")
				.matcher(normalized).find();
	}

	/** A title is branch evidence only when its suffix is not ordinary page or address text. */
	public static String inferredBranchSuffix(String title, String baseName) {
		List<String> suffixes = inferredBranchSuffixes(title, baseName);
		return suffixes.isEmpty() ? null : suffixes.getFirst();
	}

	/** Preserve every explicit branch mention so a mixed-branch Extract is not target evidence. */
	public static List<String> inferredBranchSuffixes(String text, String baseName) {
		Matcher matcher = branchSuffixMatcher(text, baseName);
		Set<String> suffixes = new LinkedHashSet<>();
		while (matcher.find()) {
			String spacedBranch = koreanSpacedBranch(text, matcher);
			String value = spacedBranch == null ? matcher.group(1) : spacedBranch;
			String normalized = normalizeIdentity(value);
			if (spacedBranch == null && value.matches("[가-힣0-9]{1,40}")
					&& !value.endsWith("점")) continue;
			if (!GENERIC_TITLE_SUFFIXES.contains(normalized)
					&& (!Character.isDigit(normalized.codePointAt(0)) || normalized.matches("[0-9]+호점"))
					&& !normalized.endsWith("대로") && !normalized.endsWith("로")
					&& !normalized.endsWith("길") && !normalized.endsWith("road")
					&& !normalized.endsWith("street") && !normalized.endsWith("avenue"))
				suffixes.add(value);
		}
		suffixes.addAll(prefixBranches(text, baseName));
		return List.copyOf(suffixes);
	}

	/** Body prose requires an explicit branch shape; ordinary verbs and particles are not branches. */
	public static List<String> explicitBodyBranchSuffixes(String text, String baseName) {
		Set<String> branches = new LinkedHashSet<>();
		Matcher matcher = branchSuffixMatcher(text, baseName);
		while (matcher.find()) {
			String spacedBranch = koreanSpacedBranch(text, matcher);
			if (spacedBranch != null) {
				branches.add(spacedBranch);
				continue;
			}
			String suffix = matcher.group(1);
			Matcher korean = KOREAN_BODY_BRANCH.matcher(suffix);
			if (korean.matches()
					&& !GENERIC_TITLE_SUFFIXES.contains(normalizeIdentity(korean.group(1))))
				branches.add(korean.group(1));
			else if (suffix.matches("[A-Z][A-Za-z0-9]{1,39}")
					&& !GENERIC_TITLE_SUFFIXES.contains(normalizeIdentity(suffix)))
				branches.add(suffix);
		}
		branches.addAll(prefixBranches(text, baseName));
		return List.copyOf(branches);
	}

	private static List<String> prefixBranches(String text, String baseName) {
		Set<String> values = new LinkedHashSet<>();
		Matcher matcher = Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])([가-힣][가-힣0-9]{0,38}점|[0-9]{1,37}호점)\\s*"
				+ baseNamePhraseBody(baseName) + "(?![\\p{L}\\p{N}])").matcher(text);
		while (matcher.find()) {
			String value = matcher.group(1);
			if (!GENERIC_TITLE_SUFFIXES.contains(normalizeIdentity(value))) values.add(value);
		}
		return List.copyOf(values);
	}

	private static Matcher branchSuffixMatcher(String text, String baseName) {
		return Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + baseNamePhraseBody(baseName)
				+ "[^\\p{L}\\p{N}]*([\\p{L}\\p{N}]{1,40})").matcher(text);
	}

	/** Only Hangul syllables may gain or lose internal whitespace in the store base name. */
	private static String baseNamePhraseBody(String baseName) {
		String normalized = Normalizer.normalize(baseName, Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		if (!normalized.matches("[가-힣\\s]+")) return exactPhraseBody(baseName);
		String compact = normalized.replaceAll("\\s+", "");
		StringJoiner body = new StringJoiner("\\s*");
		compact.codePoints().forEach(codePoint -> body.add(Pattern.quote(
				new String(Character.toChars(codePoint)))));
		return body.toString();
	}

	private static String koreanSpacedBranch(String text, Matcher matcher) {
		String first = matcher.group(1);
		if (!first.matches("[가-힣0-9]{1,40}") || KOREAN_BODY_BRANCH.matcher(first).matches())
			return null;
		if (GENERIC_TITLE_SUFFIXES.contains(normalizeIdentity(first))) return null;
		Matcher second = KOREAN_SECOND_BRANCH_TOKEN.matcher(text.substring(matcher.end(1)));
		return second.find() && !GENERIC_TITLE_SUFFIXES.contains(normalizeIdentity(second.group(1)))
				? first + " " + second.group(1) : null;
	}

	/** Only a short, bare title naming another venue overrides a target mention in the body. */
	public static boolean titleNamesAnotherStore(String title, String baseName) {
		String value = Normalizer.normalize(Objects.requireNonNull(title, "title"),
				Normalizer.Form.NFKC).strip();
		return !value.isEmpty() && value.length() <= 80
				&& !containsBaseName(value, baseName)
				&& !value.matches(".*[|:/—–].*")
				&& value.split("\\s+").length <= 4
				&& (BARE_OTHER_STORE_TITLE.matcher(value).find()
						|| BARE_KOREAN_STORE_BRANCH_TITLE.matcher(value).matches());
	}

	private static Pattern exactPhrasePattern(String expected) {
		String phrase = exactPhraseBody(expected);
		if (phrase.isEmpty()) return Pattern.compile("(?!)");
		return Pattern.compile("(?<![\\p{L}\\p{N}])" + phrase
				+ "(?![\\p{L}\\p{N}])");
	}

	private static String exactPhraseBody(String expected) {
		String normalizedExpected = Normalizer.normalize(
				Objects.requireNonNull(expected, "expected"), Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		Matcher tokens = Pattern.compile("[\\p{L}\\p{N}]+").matcher(normalizedExpected);
		StringJoiner phrase = new StringJoiner("[^\\p{L}\\p{N}]*");
		while (tokens.find()) {
			phrase.add(Pattern.quote(tokens.group()));
		}
		return phrase.toString();
	}

	static String normalizeIdentity(String value) {
		String normalized = Normalizer.normalize(Objects.requireNonNull(value, "value"),
				Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
		StringBuilder result = new StringBuilder();
		normalized.codePoints().filter(Character::isLetterOrDigit)
				.forEach(result::appendCodePoint);
		return result.toString();
	}

	/** Only use for a value already classified as a branch, never for a store name or raw text. */
	public static String normalizeBranch(String value) {
		String normalized = normalizeIdentity(value);
		if (normalized.length() > 1 && normalized.endsWith("점")
				&& !normalized.endsWith("본점") && !normalized.endsWith("직영점") && !normalized.equals("지점")
				&& !normalized.matches(".*[0-9]+호점$")) {
			return normalized.substring(0, normalized.length() - 1);
		}
		return normalized;
	}

	private static String withoutBranch(String fullName, String branchName) {
		String normalized = Normalizer.normalize(fullName, Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT);
		Matcher branch = exactPhrasePattern(branchName).matcher(normalized);
		if (!branch.find()) {
			String normalizedBranch = Normalizer.normalize(branchName, Normalizer.Form.NFKC)
					.toLowerCase(Locale.ROOT);
			return normalized.endsWith(normalizedBranch)
					? normalized.substring(0, normalized.length() - normalizedBranch.length()).strip()
					: normalized;
		}
		return (normalized.substring(0, branch.start()) + " "
				+ normalized.substring(branch.end())).strip().replaceAll("\\s+", " ");
	}

	private static boolean explicitlyDifferent(TargetProfile target, ExplicitIdentity identity) {
		if (identity.fullName() == null) return false;
		String full = normalizeIdentity(identity.fullName());
		String base = normalizeIdentity(target.baseName());
		if (full.equals(base) || full.equals(normalizeIdentity(target.target().name())))
			return false;
		if (identity.branchName() != null
				&& normalizeIdentity(withoutBranch(identity.fullName(), identity.branchName()))
						.equals(base)) return false;
		return !recognizedBranchSuffix(identity.fullName(), target.baseName());
	}

	private static boolean recognizedBranchSuffix(String fullName, String baseName) {
		String full = normalizeIdentity(fullName);
		String base = normalizeIdentity(baseName);
		if (full.endsWith(base) && full.length() > base.length()
				&& full.substring(0, full.length() - base.length()).endsWith("점")) return true;
		if (!full.startsWith(base) || full.length() <= base.length()) return false;
		String suffix = full.substring(base.length());
		return suffix.endsWith("점") || suffix.endsWith("branch")
				|| suffix.endsWith("store");
	}

	public static BranchRelation branchRelation(TargetProfile target, SearchSource source) {
		BranchRelation relation = declaredBranchRelation(target, source);
		String name = source.selectionProof() == null ? null : source.selectionProof().sourceName();
		String address = StoreAddressEvidence.observed(target, name, source.document().title(), source.document().text(),
				source.selectionProof() != null && source.selectionProof().pageKind().equals("MULTI_STORE") ? PageKind.LIST : source.pageKind());
		return corroborateAddress(target, relation, address);
	}

	public static BranchRelation corroborateAddress(TargetProfile target, BranchRelation relation, String address) {
		if (relation == BranchRelation.SAME_BRANCH) return relation;
		return switch (StoreAddressEvidence.compare(target, address)) {
			case SAME -> BranchRelation.SAME_ADDRESS;
			case DIFFERENT -> BranchRelation.ADDRESS_MISMATCH_REFERENCE;
			case UNCOMPARABLE -> relation;
		};
	}

	private static BranchRelation declaredBranchRelation(TargetProfile target, SearchSource source) {
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(source, "source");
		if (source.selectionProof() != null) return source.selectionProof().branchRelation();
		ExplicitIdentity identity = source.explicitIdentity();
		if (target.branchName() == null) {
			return identity.branchName() != null || (identity.fullName() != null
					&& recognizedBranchSuffix(identity.fullName(), target.baseName()))
					? BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN
					: BranchRelation.TARGET_BRANCH_UNSPECIFIED;
		}
		if (identity.branchName() != null) {
			return normalizeBranch(identity.branchName())
					.equals(normalizeBranch(target.branchName()))
					? BranchRelation.SAME_BRANCH : BranchRelation.OTHER_BRANCH_REFERENCE;
		}
		if (identity.fullName() != null) {
			if (normalizeIdentity(identity.fullName())
					.equals(normalizeIdentity(target.target().name())))
				return BranchRelation.SAME_BRANCH;
			return recognizedBranchSuffix(identity.fullName(), target.baseName())
					? BranchRelation.OTHER_BRANCH_REFERENCE
					: BranchRelation.BRANCH_UNSPECIFIED_REFERENCE;
		}
		return containsExactPhrase(source.document().searchableText(), target.target().name())
				? BranchRelation.SAME_BRANCH
				: BranchRelation.BRANCH_UNSPECIFIED_REFERENCE;
	}

	public static boolean sourceMentionsTarget(TargetProfile target, SearchSource source,
			String text) {
		return containsBaseName(text, target.baseName())
				|| (source.selectionProof() != null
						&& containsBaseName(text, source.selectionProof().sourceName()));
	}

	private static Comparator<SearchSource> baseComparator(Instant observedAt) {
		return Comparator.comparingInt((SearchSource source) -> source.tier().rank())
				.thenComparing(Comparator.comparingInt(
						(SearchSource source) -> source.fieldSignals().size()).reversed())
				.thenComparing((SearchSource source) -> publicationDate(source, observedAt),
						Comparator.reverseOrder())
				.thenComparingInt(source -> source.document().providerOrder())
				.thenComparing(source -> canonicalUrl(source.document().url()))
				.thenComparing(source -> source.document().sourceId());
	}

	private static Comparator<SearchSource> dynamicComparator(Instant observedAt,
			Set<String> seenHosts) {
		return Comparator.comparingInt((SearchSource source) -> source.tier().rank())
				.thenComparing(Comparator.comparingInt(
						(SearchSource source) -> source.fieldSignals().size()).reversed())
				.thenComparing((SearchSource source) -> publicationDate(source, observedAt),
						Comparator.reverseOrder())
				.thenComparingInt(source -> seenHosts.contains(
						normalizedHost(source.document().url())) ? 1 : 0)
				.thenComparingInt(source -> source.document().providerOrder())
				.thenComparing(source -> canonicalUrl(source.document().url()))
				.thenComparing(source -> source.document().sourceId());
	}

	private static LocalDate publicationDate(SearchSource source, Instant observedAt) {
		if (source.document().publishedDate() == null) {
			return LocalDate.MIN;
		}
		try {
			LocalDate parsed = LocalDate.parse(source.document().publishedDate());
			return parsed.isAfter(observedAt.atZone(ZoneOffset.UTC).toLocalDate())
					? LocalDate.MIN : parsed;
		}
		catch (DateTimeParseException invalid) {
			return LocalDate.MIN;
		}
	}

	private static String normalizedHost(URI url) {
		String host = Objects.requireNonNull(url.getHost(), "source host")
				.toLowerCase(Locale.ROOT);
		return host.startsWith("www.") ? host.substring(4) : host;
	}

	private static String bodyDigest(SourceDocument source) {
		String text = source.text().strip();
		if (text.isEmpty()) {
			return null;
		}
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(text.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static TargetSelection notRunTarget() {
		return new TargetSelection(TargetSelectionOutcome.NOT_RUN, List.of(), List.of());
	}

	private static SourceSelection notRunSelection() {
		return new SourceSelection(SourceSelectionOutcome.NOT_RUN, List.of(), List.of());
	}

	private static String optionalText(String value, String name, int maxBytes) {
		if (value == null || value.isBlank()) {
			return null;
		}
		return bounded(value, name, maxBytes, false);
	}
}
