package com.pinpop.savedplacecard.api.query;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardPage;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;

final class SavedPlaceCardQueryHttpResponses {

	private static final String PROBLEM_TYPE =
			"https://pinpop.example/problems/saved-place-card-query";
	private static final String PROBLEM_TITLE = "Saved place card query failed";
	private static final DateTimeFormatter INSTANT =
			new DateTimeFormatterBuilder().appendInstant(6).toFormatter();
	private static final Pattern INSTAGRAM_PATH = Pattern.compile(
			"/(p|reel|reels)/[A-Za-z0-9_-]{5,64}/");
	private static final Pattern CANONICAL_INSTANT = Pattern.compile(
			"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{6}Z");
	private static final Set<String> INSTAGRAM_HOSTS = Set.of(
			"instagram.com", "www.instagram.com", "m.instagram.com");
	private static final Pattern CURSOR_KID = Pattern.compile("[A-Za-z0-9_-]{1,32}");
	private static final Pattern BASE64_URL = Pattern.compile("[A-Za-z0-9_-]+");

	private SavedPlaceCardQueryHttpResponses() {
	}

	static ResponseEntity<byte[]> detail(SavedPlaceCardDetail detail) { return detail(detail, false); }
    static ResponseEntity<byte[]> detail(SavedPlaceCardDetail detail, boolean includeMapSaved) {
		try {
			validate(detail);
            if (!includeMapSaved && detail.sources().items().stream().anyMatch(source -> source.platform() != SavedPlaceCardQueryTypes.SourcePlatform.INSTAGRAM)) throw new IllegalArgumentException("Legacy source platform");
			return success(new DetailResponse(
					detail.schemaVersion(), card(detail.card()), presentation(detail.presentation()),
					source(detail.representativeSource()),
					new Sources(detail.sources().items().stream()
							.map(diagnosticInput -> SavedPlaceCardQueryHttpResponses.source(diagnosticInput)).toList(),
							detail.sources().truncated()),
					place(detail.place()), availability(detail.contentAvailability()),
					unavailable(detail.facts()), unavailable(detail.summary()),
					unavailable(detail.capabilities())));
		}
		catch (RuntimeException exception) {
			return problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
		}
	}

	static ResponseEntity<byte[]> list(SavedPlaceCardPage page) {
		try {
			validate(page);
			return success(new ListResponse(page.schemaVersion(), page.items().stream()
					.map(SavedPlaceCardQueryHttpResponses::item).toList(),
					new Page(page.page().limit(), page.page().nextCursor())));
		}
		catch (RuntimeException exception) {
			return problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
		}
	}

	static ResponseEntity<byte[]> problem(SavedPlaceCardQueryProblemCode code) {
        return problem(code.status(), code.name(), code.retryable());
    }

    static ResponseEntity<byte[]> problem(int status, String code, boolean retryable) {
        byte[] body = SavedPlaceCardQueryJson.mapper().writeValueAsBytes(new Problem(
                PROBLEM_TYPE, PROBLEM_TITLE, status, code, retryable));
        return HttpOutcomeResponse.of(response(status, MediaType.APPLICATION_PROBLEM_JSON, body), switch (code) {
            case "UNSUPPORTED_CATEGORY_FILTER", "PLACE_CARD_QUERY_INVALID", "PLACE_CARD_CURSOR_INVALID", "PLACE_CARD_NOT_FOUND",
                "PLACE_CONTRACT_REQUIRED", "PLACE_CONTRACT_RETIRED", "PLACE_DATA_EPOCH_EXPIRED", "PLACE_DATA_EPOCH_CHANGED", "REQUEST_INVALID", "NOT_FOUND" -> HttpOutcome.Result.EXCLUDED;
            default -> HttpOutcome.Result.BAD;
        });
	}

	private static ResponseEntity<byte[]> success(Object value) {
		return successBytes(SavedPlaceCardQueryJson.mapper().writeValueAsBytes(value));
	}

	static ResponseEntity<byte[]> successBytes(byte[] body) {
		return response(200, MediaType.APPLICATION_JSON, body);
	}

	private static ResponseEntity<byte[]> response(
			int status, MediaType contentType, byte[] body) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(contentType);
		headers.setContentLength(body.length);
		headers.setCacheControl("private, no-store, max-age=0");
		headers.setPragma("no-cache");
		headers.set("X-Content-Type-Options", "nosniff");
		return HttpOutcomeResponse.of(ResponseEntity.status(status).headers(headers).body(body), HttpOutcome.Result.GOOD);
	}

	private static Card card(SavedPlaceCardDetail.Card card) {
		return new Card(card.id().toString(), card.relationship().name(),
				card.storageState().name(), instant(card.savedAt()), instant(card.lastSavedAt()),
				instant(card.updatedAt()), card.revision());
	}

	private static Presentation presentation(SavedPlaceCardDetail.Presentation value) {
		return new Presentation(value.displayTitle(), value.shortDescription(),
				value.sourcePlatform().name(), value.categoryLabel(), region(value.region()),
				detailThumbnail(value.thumbnail()));
	}

	private static Source source(SavedPlaceCardQueryTypes.Source value) {
		return new Source(value.id().toString(), value.platform().name(),
				value.resolvedContentType().name(), sourceUrl(value), preview(value.preview()),
				instant(value.linkedAt()), value.representative());
	}

    private static String sourceUrl(SavedPlaceCardQueryTypes.Source value) {
        if (value.platform() == SavedPlaceCardQueryTypes.SourcePlatform.KAKAO_MAP) {
            if (value.resolvedContentType() != SavedPlaceCardQueryTypes.ResolvedContentType.PLACE || value.preview() != null
                    || !value.openUrl().matches("https://place[.]map[.]kakao[.]com/[1-9][0-9]{0,31}")) throw new IllegalArgumentException("Map source shape");
            return kakaoUrl(value.openUrl());
        }
        if (value.resolvedContentType() == SavedPlaceCardQueryTypes.ResolvedContentType.PLACE) throw new IllegalArgumentException("SNS source shape");
        return instagramUrl(value.openUrl());
    }
	private static Preview preview(SavedPlaceCardQueryTypes.Preview value) {
		return value == null ? null : new Preview(previewUrl(value.url()), instant(value.observedAt()),
				value.retentionClass());
	}

	private static DetailThumbnail detailThumbnail(
			SavedPlaceCardQueryTypes.DetailThumbnail value) {
		return value == null ? null : new DetailThumbnail(value.kind().name(),
				previewUrl(value.url()), instagramUrl(value.clickUrl()));
	}

	private static ListThumbnail listThumbnail(SavedPlaceCardQueryTypes.ListThumbnail value) {
		return value == null ? null : new ListThumbnail(value.kind().name(),
				previewUrl(value.url()));
	}

	private static Place place(SavedPlaceCardDetail.Place value) {
		Objects.requireNonNull(value.category(), "place.category");
		Objects.requireNonNull(value.address(), "place.address");
		return new Place(value.provider().name(), value.name(),
				new Category(value.category().name(), value.category().groupCode(),
						value.category().groupName()),
				value.phone(), new Address(value.address().lot(), value.address().road()),
				new Location(coordinate(value.location().longitude(), -180, 180),
						coordinate(value.location().latitude(), -90, 90)),
				kakaoUrl(value.externalUrl()), new Provenance(instant(value.provenance().observedAt()),
						value.provenance().snapshotRevision(),
						new Freshness(value.provenance().freshness().status(),
								value.provenance().freshness().reason())));
	}

	private static ContentAvailability availability(
			SavedPlaceCardDetail.ContentAvailability value) {
		return new ContentAvailability(value.originalDescription().name(), value.caption().name(),
				value.businessHours().name(), value.priceRange().name(),
				value.eventDeadline().name());
	}

	private static Unavailable unavailable(SavedPlaceCardQueryTypes.Unavailable value) {
		return new Unavailable(value.status().name(), value.reason().name());
	}

	private static Item item(SavedPlaceCardPage.Item value) {
		return new Item(value.cardId().toString(), value.displayName(), region(value.region()),
				new DisplayAddress(value.address().displayLabel(), value.address().road(),
						value.address().lot()),
				new DisplayCategory(value.category().displayLabel(), value.category().name(),
						value.category().groupCode(), value.category().groupName()),
				instant(value.lastSavedAt()), listThumbnail(value.thumbnail()));
	}

	private static Region region(SavedPlaceCardQueryTypes.Region value) {
		if (value.code() != null && !regionLabel(value.code().name()).equals(value.label())) {
			throw new IllegalArgumentException("region code and label are inconsistent");
		}
		return new Region(value.status().name(), value.code() == null ? null : value.code().name(),
				value.label(), value.reason() == null ? null : value.reason().name());
	}

	private static String instant(Instant value) {
		if (value.getNano() % 1_000 != 0) {
			throw new IllegalArgumentException("timestamp is not microsecond-aligned");
		}
		String formatted = INSTANT.format(value);
		if (!CANONICAL_INSTANT.matcher(formatted).matches()) {
			throw new IllegalArgumentException("timestamp is outside the four-digit-year contract");
		}
		return formatted;
	}

	private static String coordinate(String value, int minimum, int maximum) {
		if (!value.matches("-?(?:0|[1-9][0-9]*)\\.[0-9]{15}")) {
			throw new IllegalArgumentException("coordinate is not canonical scale-15 decimal");
		}
		BigDecimal decimal = new BigDecimal(value);
		if (decimal.signum() == 0 && value.startsWith("-")) {
			throw new IllegalArgumentException("coordinate has noncanonical negative zero");
		}
		if (decimal.compareTo(BigDecimal.valueOf(minimum)) < 0
				|| decimal.compareTo(BigDecimal.valueOf(maximum)) > 0) {
			throw new IllegalArgumentException("coordinate is outside the approved range");
		}
		return value;
	}

	private static URI uri(String value) {
		URI parsed = URI.create(value);
		if (!parsed.isAbsolute() || parsed.isOpaque() || parsed.getHost() == null
				|| parsed.getRawUserInfo() != null || parsed.getRawFragment() != null) {
			throw new IllegalArgumentException("URL is outside the public perimeter");
		}
		return parsed;
	}

	private static String instagramUrl(String value) {
		URI parsed = uri(value);
		String host = parsed.getHost().toLowerCase(Locale.ROOT);
		if (!"https".equals(parsed.getScheme()) || !INSTAGRAM_HOSTS.contains(host)
				|| parsed.getPort() != -1 || !canonicalAuthority(parsed, false)
				|| parsed.getRawQuery() != null
				|| !INSTAGRAM_PATH.matcher(parsed.getRawPath()).matches()) {
			throw new IllegalArgumentException("source URL is not canonical Instagram input");
		}
		return value;
	}

	private static String previewUrl(String value) {
		URI parsed = uri(value);
		String host = parsed.getHost().toLowerCase(Locale.ROOT);
		if (!"https".equalsIgnoreCase(parsed.getScheme())
				|| !(parsed.getPort() == -1 || parsed.getPort() == 443)
				|| !canonicalAuthority(parsed, true)
				|| !(host.equals("cdninstagram.com") || host.endsWith(".cdninstagram.com")
						|| host.equals("fbcdn.net") || host.endsWith(".fbcdn.net"))
				|| parsed.getRawPath() == null || !parsed.getRawPath().startsWith("/")) {
			throw new IllegalArgumentException("preview URL is outside the Meta CDN perimeter");
		}
		return value;
	}

	private static String kakaoUrl(String value) {
		URI parsed = uri(value);
		if (!"https".equals(parsed.getScheme())
				|| !"place.map.kakao.com".equals(parsed.getHost()) || parsed.getPort() != -1
				|| !canonicalAuthority(parsed, false)
				|| parsed.getRawQuery() != null || parsed.getRawPath() == null
				|| !parsed.getRawPath().matches("/[0-9]+")) {
			throw new IllegalArgumentException("place URL is not a canonical Kakao URL");
		}
		return value;
	}

	private static boolean canonicalAuthority(URI parsed, boolean allowExplicit443) {
		String host = parsed.getHost();
		String authority = parsed.getRawAuthority();
		return authority.equals(host)
				|| allowExplicit443 && authority.equals(host + ":443");
	}

	private static void validate(SavedPlaceCardDetail detail) {
		Objects.requireNonNull(detail.place().category(), "place.category");
		Objects.requireNonNull(detail.place().address(), "place.address");
		List<SavedPlaceCardQueryTypes.Source> sources = detail.sources().items();
		if (!sources.getFirst().equals(detail.representativeSource())
				|| !sources.getFirst().representative()
				|| sources.stream().skip(1).anyMatch(diagnosticInput -> diagnosticInput.representative())
				|| sources.stream().map(diagnosticInput -> diagnosticInput.id()).distinct().count()
						!= sources.size()) {
			throw new IllegalArgumentException("sources violate representative identity");
		}
		for (int index = 2; index < sources.size(); index++) {
			SavedPlaceCardQueryTypes.Source previous = sources.get(index - 1);
			SavedPlaceCardQueryTypes.Source current = sources.get(index);
			int time = previous.linkedAt().compareTo(current.linkedAt());
			if (time < 0 || time == 0
					&& previous.id().toString().compareTo(current.id().toString()) < 0) {
				throw new IllegalArgumentException("non-representative sources are not descending");
			}
		}
		String categoryLabel = detail.place().category().groupName() != null
				? detail.place().category().groupName() : detail.place().category().name();
		if (!detail.presentation().displayTitle().equals(detail.place().name())
				|| !Objects.equals(detail.presentation().categoryLabel(), categoryLabel)) {
			throw new IllegalArgumentException("presentation is not derived from current place");
		}
		SavedPlaceCardQueryTypes.DetailThumbnail thumbnail = detail.presentation().thumbnail();
		SavedPlaceCardQueryTypes.Preview preview = detail.representativeSource().preview();
		if (preview == null && thumbnail != null || preview != null && (thumbnail == null
				|| !preview.url().equals(thumbnail.url())
				|| !detail.representativeSource().openUrl().equals(thumbnail.clickUrl()))) {
			throw new IllegalArgumentException("detail thumbnail has the wrong URL source");
		}
	}

	private static void validate(SavedPlaceCardPage.Item item) {
		String address = item.address().road() != null
				? item.address().road() : item.address().lot();
		String category = item.category().groupName() != null
				? item.category().groupName() : item.category().name();
		if (!Objects.equals(address, item.address().displayLabel())
				|| !Objects.equals(category, item.category().displayLabel())) {
			throw new IllegalArgumentException("list fallback projection is inconsistent");
		}
	}

	private static void validate(SavedPlaceCardPage page) {
		page.items().forEach(SavedPlaceCardQueryHttpResponses::validate);
		if (page.items().stream().map(SavedPlaceCardPage.Item::cardId).distinct().count()
				!= page.items().size()) {
			throw new IllegalArgumentException("list contains duplicate cards");
		}
		for (int index = 1; index < page.items().size(); index++) {
			SavedPlaceCardPage.Item previous = page.items().get(index - 1);
			SavedPlaceCardPage.Item current = page.items().get(index);
			int time = previous.lastSavedAt().compareTo(current.lastSavedAt());
			if (time < 0 || time == 0
					&& previous.cardId().toString().compareTo(current.cardId().toString()) < 0) {
				throw new IllegalArgumentException("list is not in descending keyset order");
			}
		}
		if (page.page().nextCursor() != null && !cursor(page.page().nextCursor())) {
			throw new IllegalArgumentException("next cursor has invalid outer grammar");
		}
	}

	private static boolean cursor(String value) {
		if (value.isEmpty() || value.length() > 512
				|| value.chars().anyMatch(character -> character > 0x7f)) {
			return false;
		}
		String[] segments = value.split("\\.", -1);
		return segments.length == 4 && "ppcq1".equals(segments[0])
				&& CURSOR_KID.matcher(segments[1]).matches()
				&& canonicalBase64Url(segments[2], 41)
				&& canonicalBase64Url(segments[3], 32);
	}

	private static boolean canonicalBase64Url(String value, int expectedBytes) {
		if (!BASE64_URL.matcher(value).matches() || value.indexOf('=') >= 0) {
			return false;
		}
		try {
			byte[] decoded = Base64.getUrlDecoder().decode(value);
			return decoded.length == expectedBytes && value.equals(
					Base64.getUrlEncoder().withoutPadding().encodeToString(decoded));
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	private static String regionLabel(String code) {
		return switch (code ){
			case "SEOUL" -> "서울";
			case "BUSAN" -> "부산";
			case "DAEGU" -> "대구";
			case "INCHEON" -> "인천";
			case "GWANGJU" -> "광주";
			case "DAEJEON" -> "대전";
			case "ULSAN" -> "울산";
			case "SEJONG" -> "세종";
			case "GYEONGGI" -> "경기";
			case "GANGWON" -> "강원";
			case "CHUNGBUK" -> "충북";
			case "CHUNGNAM" -> "충남";
			case "JEONBUK" -> "전북";
			case "JEONNAM" -> "전남";
			case "GYEONGBUK" -> "경북";
			case "GYEONGNAM" -> "경남";
			case "JEJU" -> "제주";
			default -> { throw new IllegalArgumentException("unknown region code"); }
		};
	}

	record DetailResponse(String schemaVersion, Card card, Presentation presentation,
			Source representativeSource, Sources sources, Place place,
			ContentAvailability contentAvailability, Unavailable facts, Unavailable summary,
			Unavailable capabilities) {
	}

	record Card(String id, String relationship, String storageState, String savedAt,
			String lastSavedAt, String updatedAt, long revision) {
	}

	record Presentation(String displayTitle, String shortDescription, String sourcePlatform,
			String categoryLabel, Region region, DetailThumbnail thumbnail) {
	}

	record Source(String id, String platform, String resolvedContentType, String openUrl,
			Preview preview, String linkedAt, boolean isRepresentative) {
	}

	record Preview(String url, String observedAt, String retentionClass) {
	}

	record Sources(List<Source> items, boolean truncated) {
	}

	record Place(String provider, String name, Category category, String phone, Address address,
			Location location, String externalUrl, Provenance provenance) {
	}

	record Category(String name, String groupCode, String groupName) {
	}

	record Address(String lot, String road) {
	}

	record Location(String longitude, String latitude) {
	}

	record Provenance(String observedAt, int snapshotRevision, Freshness freshness) {
	}

	record Freshness(String status, String reason) {
	}

	record ContentAvailability(String originalDescription, String caption,
			String businessHours, String priceRange, String eventDeadline) {
	}

	record Unavailable(String status, String reason) {
	}

	record Region(String status, String code, String label, String reason) {
	}

	record DetailThumbnail(String kind, String url, String clickUrl) {
	}

	record ListResponse(String schemaVersion, List<Item> items, Page page) {
	}

	record Item(String cardId, String displayName, Region region, DisplayAddress address,
			DisplayCategory category, String lastSavedAt, ListThumbnail thumbnail) {
	}

	record DisplayAddress(String displayLabel, String road, String lot) {
	}

	record DisplayCategory(String displayLabel, String name, String groupCode,
			String groupName) {
	}

	record ListThumbnail(String kind, String url) {
	}

	record Page(int limit, String nextCursor) {
	}

	record Problem(String type, String title, int status, String code, boolean retryable) {
	}
}
