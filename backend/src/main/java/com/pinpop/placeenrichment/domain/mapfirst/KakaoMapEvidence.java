package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Stage.CAPTURE;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Branch.*;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Kakao-specific heading boundaries, not a generic webpage or semantic fact classifier. */
public final class KakaoMapEvidence {
	public static final String VERSION = "kakao-map-blocks.v1";
	public static final String BASIC_SOURCE = "kakao-map-basic";
	public static final String REVIEW_SOURCE = "kakao-map-review";
	private static final Pattern HEADING = Pattern.compile("(?m)^(#{1,6})[ \\t]+(.+?)[ \\t]*\\r?$");
	private KakaoMapEvidence() { }

	public enum Kind { BASIC, REVIEW, REVIEW_SUMMARY, CONTAINER, OMITTED, UNKNOWN }
	public enum Outcome { USABLE, FETCH_FAILED, EMPTY, SHELL_ONLY, UNRECOGNIZED, CONTENT_INVALID, ACCESS_BLOCKED }

	public static URI placeUrl(String placeId) {
		require(placeId != null && placeId.matches("[1-9][0-9]*"), "canonical Kakao place ID required");
		return URI.create("https://place.map.kakao.com/" + placeId);
	}

	public static Map<String, Object> request(String placeId) {
		Map<String, Object> request = new java.util.LinkedHashMap<>(
				extractRequest(List.of(placeUrl(placeId)), ExtractDepth.ADVANCED));
		request.put("timeout", 60);
		return Map.copyOf(request);
	}

	/** Both provider lists participate in ownership and access checks; there is no map retry. */
	public static Capture capture(String placeId, BasicBatch reply) {
		URI expected = placeUrl(placeId);
		Objects.requireNonNull(reply, "reply");
		boolean foreign = reply.results().stream().anyMatch(result -> !bound(expected, result.requestedUrl()))
				|| reply.failedResults().stream().anyMatch(failure -> !bound(expected, failure.requestedUrl()));
		if (reply.failedResults().stream().anyMatch(failure -> failure.kind().accessBlocked())
				|| reply.results().stream().anyMatch(result -> result.coverage() == SourceCoverage.BLOCKED))
			return empty(expected, Outcome.ACCESS_BLOCKED, SourceCoverage.BLOCKED);
		if (foreign) return empty(expected, Outcome.CONTENT_INVALID, SourceCoverage.UNKNOWN);
		if (reply.results().size() > 1 || reply.failedResults().size() > 1
				|| !reply.results().isEmpty() && !reply.failedResults().isEmpty())
			return empty(expected, Outcome.CONTENT_INVALID, SourceCoverage.UNKNOWN);
		if (reply.results().isEmpty()) return empty(expected, reply.failedResults().isEmpty()
				? Outcome.EMPTY : Outcome.FETCH_FAILED, SourceCoverage.UNKNOWN);
		ProviderResult result = reply.results().getFirst();
		if (!bound(expected, result.returnedUrl()) || result.finalUrl() != null
				&& !bound(expected, result.finalUrl()) || result.coverage() == SourceCoverage.BLOCKED)
			return empty(expected, finalFailure(result.coverage()), result.coverage());
		if (result.text().isBlank()) return empty(expected, Outcome.EMPTY, result.coverage());
		List<Block> blocks = split(result.text());
		boolean usable = blocks.stream().anyMatch(block -> retained(block.kind()) && block.hasUsableBody());
		Outcome outcome = usable ? Outcome.USABLE : isBoilerplateOnly(result.searchableText())
				|| blocks.stream().noneMatch(block -> (block.kind() == Kind.UNKNOWN
						|| block.kind() == Kind.CONTAINER) && block.hasBody())
				? Outcome.SHELL_ONLY : Outcome.UNRECOGNIZED;
		return new Capture(expected, result.title(), result.coverage(), outcome, blocks);
	}

	/** Classification shared by the actual final-binding failure boundary. Access checks
	 * still run first: BLOCKED is not a second reachable public capture route. */
	private static Outcome finalFailure(SourceCoverage coverage) {
		return coverage == SourceCoverage.BLOCKED
						? Outcome.ACCESS_BLOCKED : Outcome.CONTENT_INVALID;
	}

	private static boolean bound(URI expected, URI actual) {
		return actual != null && expected.getScheme().equalsIgnoreCase(actual.getScheme())
				&& expected.getHost().equalsIgnoreCase(actual.getHost())
				&& expected.getPath().equals(actual.getPath()) && actual.getRawQuery() == null
				&& actual.getRawUserInfo() == null && actual.getPort() == -1;
	}

	private static Capture empty(URI url, Outcome outcome, SourceCoverage coverage) {
		return new Capture(url, "", coverage, outcome, List.of());
	}

	private static List<Block> split(String text) {
		Matcher matcher = HEADING.matcher(text);
		List<Block> blocks = new ArrayList<>();
		ArrayDeque<Boundary> parents = new ArrayDeque<>();
		Kind kind = Kind.UNKNOWN;
		int boundary = 0, activeLevel = 0, ordinal = 0;
		while (matcher.find() ){
			int level = matcher.group(1).length();
			Kind next = headingKind(matcher.group(2));
			while (!parents.isEmpty() && parents.peek().level() >= level) parents.pop();
			boolean mapRoot = matcher.group(2).replaceAll("[ \\t]", "").equals("카카오맵본문");
			if (!parents.isEmpty()) {
				Kind parent = parents.peek().kind();
				// Descendants cannot escape excluded/unknown modules or promote a review to basic data.
				if (parent == Kind.OMITTED) next = Kind.OMITTED;
				else if (parent == Kind.UNKNOWN && !mapRoot) next = Kind.UNKNOWN;
				else if (next != Kind.OMITTED && (parent == Kind.REVIEW || parent == Kind.REVIEW_SUMMARY))
					next = parent;
				else if (parent == Kind.BASIC && next == Kind.UNKNOWN) next = Kind.BASIC;
			}
			parents.push(new Boundary(level, next));
			if (next == kind && activeLevel > 0 && level > activeLevel) continue;
			if (matcher.start() > boundary)
				blocks.add(new Block(++ordinal, kind, text.substring(boundary, matcher.start())));
			boundary = matcher.start();
			kind = next;
			activeLevel = level;
		}
		if (boundary < text.length()) blocks.add(new Block(++ordinal, kind, text.substring(boundary)));
		return List.copyOf(blocks);
	}

	private record Boundary(int level, Kind kind) { }

	private static Kind headingKind(String title) {
		String heading = title.replaceAll("[ \\t]", "").replaceAll("[0-9]+$", "");
		if (heading.equals("카카오맵본문") || heading.startsWith("장소명")) return Kind.CONTAINER;
		if (List.of("장소기본정보", "기본정보", "매장정보", "메뉴", "메뉴보기").contains(heading))
			return Kind.BASIC;
		if (List.of("리뷰요약", "후기요약").contains(heading)) return Kind.REVIEW_SUMMARY;
		if (List.of("리뷰", "후기", "블로그리뷰", "블로그", "방문자후기").contains(heading)) return Kind.REVIEW;
		if (heading.contains("랭킹") || heading.contains("시간별방문자")
				|| heading.contains("주변") || heading.contains("서비스이용정보")
				|| heading.contains("다른가게") || heading.contains("다른매장")
				|| heading.contains("지도검색")
				|| heading.contains("리뷰사진")) return Kind.OMITTED;
		return Kind.UNKNOWN;
	}

	private static boolean retained(Kind kind) {
		return kind == Kind.BASIC || kind == Kind.REVIEW || kind == Kind.REVIEW_SUMMARY;
	}

	public record Block(int ordinal, Kind kind, String rawText) {
		public Block { Objects.requireNonNull(kind); Objects.requireNonNull(rawText); }
		boolean hasBody() { return rawText.lines().anyMatch(line -> !line.isBlank() && !line.startsWith("#")); }
		boolean hasUsableBody() {
			// A UI notice on one line must not erase independent evidence on another line.
			return rawText.lines().filter(line -> !line.isBlank() && !line.startsWith("#"))
					.anyMatch(line -> !isBoilerplateOnly(line) && !List.of("고객센터", "공지사항",
							"검색", "검색어 전체 삭제", "정보 수정 제안").contains(line.strip()));
		}
		@Override public String toString() { return "Block[ordinal=" + ordinal + ", kind=" + kind + ", raw=<redacted>]"; }
	}

	public record Capture(URI url, String title, SourceCoverage coverage, Outcome outcome, List<Block> blocks) {
		public Capture { blocks = List.copyOf(blocks); Objects.requireNonNull(coverage); Objects.requireNonNull(outcome); }
		public boolean usable() { return outcome == Outcome.USABLE; }
		public boolean hardStop() { return outcome == Outcome.ACCESS_BLOCKED; }
		private List<String> retainedTexts() {
			return List.of(true, false).stream().map(basic -> blocks.stream()
					.filter(block -> block.hasUsableBody() && (basic ? block.kind() == Kind.BASIC
							: block.kind() == Kind.REVIEW || block.kind() == Kind.REVIEW_SUMMARY))
					.map(diagnosticInput -> diagnosticInput.rawText()).collect(java.util.stream.Collectors.joining("\n"))).toList();
		}
		public boolean inputLimited() {
			return usable() && retainedTexts().stream().filter(text -> !text.isEmpty())
					.anyMatch(text -> bytes(title) + bytes(text) > INPUT_BYTE_CAP);
		}
		public FlashInput flashInput() {
			require(usable(), "map Flash input requires usable blocks");
			return inputLimited() ? new FlashInput(FlashInputOutcome.INPUT_LIMIT, List.of())
					: new FlashInput(FlashInputOutcome.READY, sources());
		}
		public List<SourceDocument> sources() {
			if (!usable() || inputLimited()) return List.of();
			List<SourceDocument> sources = new ArrayList<>();
			List<String> texts = retainedTexts();
			for (int index = 0; index < texts.size(); index++) {
				if (!texts.get(index).isEmpty()) sources.add(new SourceDocument(index == 0 ? BASIC_SOURCE : REVIEW_SOURCE,
						url, title, texts.get(index), null, sources.size()));
			}
			return List.copyOf(sources);
		}
		public boolean supports(Field field, EvidenceLocator locator) {
			boolean basic = BASIC_SOURCE.equals(locator.sourceId());
			if (!basic && (field != Field.FEATURE_REVIEW || !REVIEW_SOURCE.equals(locator.sourceId()))) return false;
			return usable() && locator.quote() != null && !locator.quote().isBlank()
					&& blocks.stream().anyMatch(block -> (basic ? block.kind() == Kind.BASIC
							: block.kind() == Kind.REVIEW || block.kind() == Kind.REVIEW_SUMMARY)
						&& block.hasUsableBody() && EvidenceQuoteMatcher.contains(block.rawText(), locator.quote()));
		}
		@Override public String toString() { return "Capture[outcome=" + outcome + ", coverage=" + coverage
				+ ", blockCount=" + blocks.size() + ", content=<redacted>]"; }
	}
}
