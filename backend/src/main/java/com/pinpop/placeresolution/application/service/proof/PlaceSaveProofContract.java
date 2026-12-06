package com.pinpop.placeresolution.application.service.proof;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;

final class PlaceSaveProofContract {

	static final int VERSION = 1;

	static final String PURPOSE = "SAVED_PLACE_CARD_BATCH_V1";

	static final String RESOLUTION_SCHEMA_VERSION =
			"instagram-place-candidate-resolution.v2";

	static final int SNAPSHOT_REVISION = 1;

	static final String PLATFORM = "INSTAGRAM";

	static final String PREVIEW_RETENTION = "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1";

	static final long TTL_SECONDS = 900;

	static final long ALLOWED_FUTURE_SKEW_SECONDS = 30;

	static final int MAX_PLAINTEXT_BYTES = 98_304;

	static final int MAX_TOKEN_BYTES = 135_168;

	static final int MAX_CIPHERTEXT_AND_TAG_BYTES = MAX_PLAINTEXT_BYTES + 16;

	static final int MAX_CANDIDATES = 50;

	static final int MAX_SELECTIONS = 10;

	static final String WIRE_PREFIX = "ppsp1";

	static final String AAD_CONTEXT = "pinpop-place-save-proof-v1";

	private static final Pattern DIRECT_INSTAGRAM_PATH = Pattern.compile(
			"/(p|reel|reels)/[A-Za-z0-9_-]{5,64}/");

	private static final Set<String> INSTAGRAM_HOSTS =
			Set.of("instagram.com", "www.instagram.com", "m.instagram.com");

	private PlaceSaveProofContract() {
	}

	static void validatePayloadInvariants(PlaceSaveProofClaims claims) {
		if (!RESOLUTION_SCHEMA_VERSION.equals(claims.resolutionSchemaVersion())
				|| claims.snapshotRevision() != SNAPSHOT_REVISION
				|| claims.issuedAt() < 0
				|| claims.providerSnapshotObservedAt() != claims.issuedAt()
				|| claims.issuedAt() > Long.MAX_VALUE - TTL_SECONDS
				|| claims.expiresAt() != claims.issuedAt() + TTL_SECONDS
				|| !PlaceResolutionContract.REQUEST_ID_PATTERN.matcher(claims.requestId()).matches()) {
			throw invalid();
		}
		validateSource(claims.source(), claims.providerSnapshotObservedAt());
		if (claims.candidates().isEmpty() || claims.candidates().size() > MAX_CANDIDATES) {
			throw invalid();
		}
		Set<String> candidateIds = new HashSet<>();
		int previousContext = 0;
		int previousRank = 0;
		for (PlaceSaveProofClaims.Candidate candidate : claims.candidates()) {
			validateCandidate(candidate);
			int context = Integer.parseInt(candidate.placeContextId().substring(3));
			if (context < previousContext
					|| (context == previousContext && candidate.providerRank() <= previousRank)
					|| !candidateIds.add(candidate.candidateId())) {
				throw invalid();
			}
			previousRank = context == previousContext ? candidate.providerRank() : 0;
			previousContext = context;
			previousRank = candidate.providerRank();
		}
	}

	static void validateSource(
			PlaceSaveProofClaims.Source source,
			long providerSnapshotObservedAt) {
		if (!validNormalizedInstagramUrl(source.normalizedUrl())
				|| !PLATFORM.equals(source.platform())
				|| !("POST".equals(source.resolvedContentType())
						|| "REEL".equals(source.resolvedContentType())
						|| "UNKNOWN".equals(source.resolvedContentType()))) {
			throw invalid();
		}
		PlaceSaveProofClaims.PreviewObservation preview = source.previewObservation();
		if (preview != null && (!validPreviewUrl(preview.url())
				|| preview.observedAt() < 0
				|| preview.observedAt() > providerSnapshotObservedAt
				|| !PREVIEW_RETENTION.equals(preview.retentionClass()))) {
			throw invalid();
		}
	}

	private static void validateCandidate(PlaceSaveProofClaims.Candidate candidate) {
		if (!PlaceResolutionContract.PLACE_CONTEXT_ID_PATTERN
				.matcher(candidate.placeContextId()).matches()
				|| !PlaceResolutionContract.CANDIDATE_ID_PATTERN
						.matcher(candidate.candidateId()).matches()
				|| !candidate.candidateId().equals("kc-"
						+ candidate.placeContextId().substring(3) + "-" + candidate.providerRank())
				|| !"KAKAO".equals(candidate.provider())
				|| !PlaceResolutionContract.PROVIDER_PLACE_ID_PATTERN
						.matcher(candidate.providerPlaceId()).matches()
				|| candidate.providerRank() < 1 || candidate.providerRank() > 5
				|| !("VERIFIED".equals(candidate.regionMatch())
						|| "UNVERIFIED".equals(candidate.regionMatch())
						|| "NOT_CONSTRAINED".equals(candidate.regionMatch()))) {
			throw invalid();
		}
		requireNonblank(candidate.captionPlaceName());
		requireNonblank(candidate.placeName());
		requireNullableNonblank(candidate.categoryName());
		requireNullableNonblank(candidate.categoryGroupCode());
		requireNullableNonblank(candidate.categoryGroupName());
		requireNullableNonblank(candidate.phone());
		requireNullableNonblank(candidate.addressName());
		requireNullableNonblank(candidate.roadAddressName());
		if (candidate.addressName() == null && candidate.roadAddressName() == null
				|| candidate.longitude().compareTo(BigDecimal.valueOf(-180)) < 0
				|| candidate.longitude().compareTo(BigDecimal.valueOf(180)) > 0
				|| candidate.latitude().compareTo(BigDecimal.valueOf(-90)) < 0
				|| candidate.latitude().compareTo(BigDecimal.valueOf(90)) > 0
				|| !validPlaceUrl(candidate.placeUrl(), candidate.providerPlaceId())) {
			throw invalid();
		}
	}

	static String canonicalCoordinate(BigDecimal value) {
		BigDecimal normalized = value.stripTrailingZeros();
		if (normalized.signum() == 0) {
			return "0";
		}
		long precision = normalized.precision();
		long scale = normalized.scale();
		long plainLength = scale <= 0
				? precision - scale
				: scale < precision ? precision + 1 : scale + 2;
		if (normalized.signum() < 0) {
			plainLength++;
		}
		if (plainLength > MAX_PLAINTEXT_BYTES) {
			throw new CanonicalPlaceSaveProofJson.PayloadTooLargeException();
		}
		return normalized.toPlainString();
	}

	private static void requireNonblank(String value) {
		if (value == null || value.isBlank()) {
			throw invalid();
		}
		requireWellFormedUnicode(value);
	}

	private static void requireNullableNonblank(String value) {
		if (value != null) {
			requireNonblank(value);
		}
	}

	static void requireWellFormedUnicode(String value) {
		if (value == null) {
			throw invalid();
		}
		for (int index = 0; index < value.length(); ) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(index + 1))) {
					throw invalid();
				}
				index += 2;
			}
			else if (Character.isLowSurrogate(current)) {
				throw invalid();
			}
			else {
				index++;
			}
		}
	}

	private static boolean validPreviewUrl(String value) {
		if (value == null) {
			return false;
		}
		requireWellFormedUnicode(value);
		if (value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length > 4096) {
			return false;
		}
		try {
			URI uri = new URI(value);
			String host = uri.getHost();
			String path = uri.getRawPath();
			String normalizedHost = host == null ? null : host.toLowerCase(Locale.ROOT);
			return uri.isAbsolute() && !uri.isOpaque()
					&& "https".equalsIgnoreCase(uri.getScheme())
					&& uri.getRawUserInfo() == null && uri.getRawFragment() == null
					&& (uri.getPort() == -1 || uri.getPort() == 443)
					&& host != null
					&& host.chars().allMatch(character -> character < 128)
					&& !host.endsWith(".") && uri.getRawAuthority() != null
					&& !uri.getRawAuthority().contains("%")
					&& allowedPreviewHost(normalizedHost) && path != null && !path.isEmpty()
					&& path.charAt(0) == '/';
		}
		catch (URISyntaxException exception) {
			return false;
		}
	}

	private static boolean validNormalizedInstagramUrl(String value) {
		try {
			URI uri = new URI(value);
			String host = uri.getHost() == null
					? null : uri.getHost().toLowerCase(Locale.ROOT);
			return uri.isAbsolute() && !uri.isOpaque() && "https".equals(uri.getScheme())
					&& INSTAGRAM_HOSTS.contains(host) && uri.getRawUserInfo() == null
					&& uri.getPort() == -1 && uri.getRawQuery() == null
					&& uri.getRawFragment() == null && uri.getRawPath() != null
					&& DIRECT_INSTAGRAM_PATH.matcher(uri.getRawPath()).matches();
		}
		catch (URISyntaxException | NullPointerException exception) {
			return false;
		}
	}

	private static boolean allowedPreviewHost(String host) {
		return host.equals("cdninstagram.com") || host.endsWith(".cdninstagram.com")
				|| host.equals("fbcdn.net") || host.endsWith(".fbcdn.net");
	}

	static boolean validPlaceUrl(String value, String providerPlaceId) {
		try {
			URI uri = new URI(value);
			return uri.isAbsolute() && !uri.isOpaque() && "https".equals(uri.getScheme())
					&& "place.map.kakao.com".equals(uri.getHost())
					&& uri.getRawUserInfo() == null && uri.getPort() == -1
					&& uri.getRawQuery() == null && uri.getRawFragment() == null
					&& ("/" + providerPlaceId).equals(uri.getRawPath());
		}
		catch (URISyntaxException | NullPointerException exception) {
			return false;
		}
	}

	private static IllegalArgumentException invalid() {
		return new IllegalArgumentException("place save proof payload is invalid");
	}
}
