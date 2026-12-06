package com.pinpop.placeenrichment.evaluation.runner;

import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pinpop.placeenrichment.evaluation.core.EvaluationContract.SourceDocument;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Versioned conversion from Tavily Search wire results to the approved Search10 contract. */
final class EvaluationLiveSearchMapper {

	static final String VERSION = "search10-live-search-mapper.v3";

	private static final ObjectMapper JSON = JsonMapper.builder().build();
	private static final Pattern LIST_PATH = Pattern.compile(
			"(?iu)(?:^|/)(?:search|list|lists|category|categories|tag|tags|collection|collections)(?:/|$)");
	private static final Pattern LIST_TITLE = Pattern.compile(
			"(?iu)(?:\\b(?:top|best)\\s*\\d+\\b|\\d+\\s*(?:곳|places?|restaurants?|cafes?)\\b|"
					+ "(?:맛집|카페)\\s*(?:추천|목록|리스트))");
	private static final Pattern OFFICIAL = Pattern.compile("(?iu)(?:공식|official)");
	private static final Set<String> RESERVATION_HOSTS = Set.of(
			"catchtable.net", "tablecheck.com", "tabling.co.kr", "opentable.com");
	private static final Set<String> ORDERING_HOSTS = Set.of(
			"baemin.com", "yogiyo.co.kr", "coupangeats.com");
	private static final Set<String> EDITORIAL_HOSTS = Set.of(
			"blog.naver.com", "tistory.com", "brunch.co.kr", "medium.com");

	private EvaluationLiveSearchMapper() { }

	static MappedSearch parse(byte[] body, TargetProfile target) {
		Objects.requireNonNull(body, "body");
		Objects.requireNonNull(target, "target");
		JsonNode root = JSON.readTree(body);
		JsonNode results = root == null ? null : root.get("results");
		if (results == null || !results.isArray() || results.size() > SEARCH_RESULT_CAP)
			throw new IllegalArgumentException("invalid Search result envelope");
		List<SearchSource> sources = new ArrayList<>();
		for (int index = 0; index < results.size(); index++) {
			JsonNode item = results.get(index);
			String url = string(item, "url");
			String raw = string(item, "raw_content");
			SourceCoverage coverage = raw == null || raw.isBlank()
					? SourceCoverage.PARTIAL : SourceCoverage.FULL;
			if (raw == null || raw.isBlank()) raw = string(item, "content");
			if (url == null || raw == null || raw.isBlank()) continue;
			try {
				URI parsed = URI.create(url);
				String title = Objects.toString(string(item, "title"), "");
				String id = "s-" + index + "-" + EvaluationRunProtocol.sha256(
						url.getBytes(StandardCharsets.UTF_8)).substring(0, 16);
				SourceDocument document = new SourceDocument(id, parsed, title, raw,
						publishedDate(item), index, score(item));
				PageKind pageKind = pageKind(item, document, target);
				SourceTier tier = tier(item, document, target, pageKind);
				ExplicitIdentity identity = identity(item, document, target);
				sources.add(new SearchSource(document, pageKind, tier, coverage, identity,
						Map.of("mappingVersion", VERSION)));
			}
			catch (RuntimeException invalidMember) { }
		}
		if (!results.isEmpty() && sources.isEmpty())
			throw new IllegalArgumentException("all Search result members are invalid");
		return new MappedSearch(List.copyOf(sources), credits(root));
	}

	private static PageKind pageKind(JsonNode item, SourceDocument source,
			TargetProfile target) {
		Set<String> branches = new HashSet<>();
		for (String value : inferredBranchSuffixes(source.title(), target.baseName()))
			branches.add(normalizeBranch(value));
		for (String value : explicitBodyBranchSuffixes(source.text(), target.baseName()))
			branches.add(normalizeBranch(value));
		if (branches.size() > 1) return PageKind.LIST;
		String declared = string(item, "page_kind");
		if (declared != null) {
			if ("list".equalsIgnoreCase(declared)) return PageKind.LIST;
			if ("detail".equalsIgnoreCase(declared)) return PageKind.DETAIL;
		}
		String path = Objects.toString(source.url().getPath(), "");
		if (LIST_PATH.matcher(path).find() || LIST_TITLE.matcher(source.title()).find())
			return PageKind.LIST;
		return containsBaseName(source.title(), target.baseName())
				? PageKind.DETAIL : PageKind.UNKNOWN;
	}

	private static SourceTier tier(JsonNode item, SourceDocument source, TargetProfile target,
			PageKind pageKind) {
		String declared = string(item, "source_type");
		if (declared != null) {
			try { return SourceTier.valueOf(declared.toUpperCase(Locale.ROOT)); }
			catch (IllegalArgumentException ignored) { }
		}
		String host = normalizedHost(source.url());
		if (matchesHost(host, RESERVATION_HOSTS)) return SourceTier.RESERVATION;
		if (matchesHost(host, ORDERING_HOSTS)) return SourceTier.ORDERING;
		if (matchesHost(host, EDITORIAL_HOSTS)) return SourceTier.EDITORIAL;
		boolean exact = containsBaseName(source.searchableText(), target.baseName());
		if (exact && OFFICIAL.matcher(source.title()).find()) return SourceTier.OFFICIAL_STORE;
		if (exact && pageKind == PageKind.DETAIL) return SourceTier.BRAND;
		return SourceTier.OTHER;
	}

	private static ExplicitIdentity identity(JsonNode item, SourceDocument source,
			TargetProfile target) {
		String text = source.searchableText();
		String declaredName = observable(string(item, "place_name"), text);
		String declaredBranch = observable(string(item, "branch_name"), text);
		String declaredAddress = observable(string(item, "address"), text);
		if (declaredName != null && declaredBranch == null)
			declaredBranch = inferredBranchSuffix(declaredName, target.baseName());
		if (declaredName != null || declaredBranch != null || declaredAddress != null)
			return new ExplicitIdentity(declaredName, declaredBranch, declaredAddress);

		String address = com.pinpop.placeenrichment.evaluation.core.StoreAddressEvidence.observed(
				target, null, source.title(), source.text(), pageKind(item, source, target));
		String base = target.baseName();
		if (titleNamesAnotherStore(source.title(), base))
			return new ExplicitIdentity(source.title().strip(), null, address);
		String branch = inferredBranchSuffix(source.title(), base);
		if (branch == null) {
			List<String> bodyBranches = explicitBodyBranchSuffixes(source.text(), base);
			if (bodyBranches.size() == 1) branch = bodyBranches.getFirst();
		}
		if (branch != null) {
			return new ExplicitIdentity(null, branch, address);
		}
		if (target.branchName() != null && contains(text, target.target().name())) {
			return new ExplicitIdentity(target.target().name(), target.branchName(), address);
		}
		return new ExplicitIdentity(null, null, address);
	}

	private static String normalizeBranch(String value) {
		return Normalizer.normalize(value, Normalizer.Form.NFKC)
				.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
	}

	private static String observable(String value, String text) {
		return value != null && !value.isBlank() && contains(text, value) ? value : null;
	}

	private static boolean contains(String container, String expected) {
		if (container == null || expected == null || expected.isBlank()) return false;
		return Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + phrase(expected)
				+ "(?![\\p{L}\\p{N}])").matcher(container).find();
	}

	private static String phrase(String value) {
		Matcher tokens = Pattern.compile("[\\p{L}\\p{N}]+").matcher(
				Normalizer.normalize(value, Normalizer.Form.NFKC));
		List<String> parts = new ArrayList<>();
		while (tokens.find()) parts.add(Pattern.quote(tokens.group()));
		return String.join("[^\\p{L}\\p{N}]*", parts);
	}

	private static String normalizedHost(URI value) {
		String host = value.getHost();
		if (host == null) throw new IllegalArgumentException("Search URL host is missing");
		host = host.toLowerCase(Locale.ROOT);
		return host.startsWith("www.") ? host.substring(4) : host;
	}

	private static boolean matchesHost(String value, Set<String> suffixes) {
		return suffixes.stream().anyMatch(suffix -> value.equals(suffix)
				|| value.endsWith("." + suffix));
	}

	private static BigDecimal credits(JsonNode root) {
		JsonNode value = root == null ? null : root.path("usage").get("credits");
		return value != null && value.isNumber() && value.decimalValue().signum() >= 0
				? value.decimalValue() : null;
	}

	private static BigDecimal score(JsonNode item) {
		JsonNode value = item == null ? null : item.get("score");
		if (value == null || !value.isNumber()) return null;
		BigDecimal score = value.decimalValue();
		return score.signum() >= 0 && score.compareTo(BigDecimal.ONE) <= 0 ? score : null;
	}

	private static String publishedDate(JsonNode item) {
		String date = string(item, "published_date");
		return date != null && date.getBytes(StandardCharsets.UTF_8).length <= 64 ? date : null;
	}

	private static String string(JsonNode object, String key) {
		JsonNode value = object == null ? null : object.get(key);
		return value != null && value.isString() ? value.stringValue() : null;
	}

	record MappedSearch(List<SearchSource> sources, BigDecimal credits) { }
}
