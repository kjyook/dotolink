package com.pinpop.extraction.infrastructure.apify;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;

import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.Caption;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.Coverage;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.application.port.out.Provenance;
import com.pinpop.extraction.application.port.out.ResolvedContentType;
import com.pinpop.extraction.application.port.out.SourceDocument;
import com.pinpop.extraction.application.port.out.SourcePreviewObservation;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorCode;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorDiagnostic;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorParse;
import tools.jackson.databind.JsonNode;

/**
 * Turns a dataset response into a caption document, but only when the returned item provably
 * describes the exact requested target.
 *
 * <p>Every rejection here is fail-closed: an ambiguous, fanned-out, over-wide or mismatched result
 * produces a failure outcome and no document, so downstream extraction never runs on content that
 * might belong to something else.
 */
final class DatasetBinder {

	private static final DateTimeFormatter COLLECTED_AT_FORMATTER =
			DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
				.withZone(ZoneOffset.UTC);

	private final Clock clock;

	DatasetBinder(Clock clock) {
		this.clock = clock;
	}

	/** The adopted document, or the failure that stopped it from being adopted. */
	record Binding(
			AcquisitionOutcome outcome,
			SourceDocument document,
			SourcePreviewObservation sourcePreview,
			ProviderErrorDiagnostic providerError) {

		Binding diagnosed(ProviderErrorDiagnostic diagnostic) {
			return new Binding(outcome, document, sourcePreview, diagnostic);
		}

		static Binding rejected(String reasonCode) {
			return new Binding(ProviderOutcomes.failed(reasonCode), null, null,
					ProviderErrorDiagnostic.notEvaluated());
		}
	}

	Binding bind(
			JsonNode root,
			NormalizedInstagramUrl target,
			RunSnapshot run,
			ApifyConfiguration configuration,
			CaptionAcquisitionProfile profile) throws ApifyProtocolException {
		Binding cardinalityFailure = requireExactlyOneItem(root);
		if (cardinalityFailure != null) {
			return cardinalityFailure.diagnosed(shapeDiagnostic(profile));
		}
		JsonNode item = root.get(0);
		if (!isStrictlyProjectedItem(item, profile)) {
			return Binding.rejected("APIFY_RESULT_SHAPE_INVALID").diagnosed(shapeDiagnostic(profile));
		}
		ProviderErrorDiagnostic diagnostic = profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1
				? classifyError(item.get("error")) : ProviderErrorDiagnostic.notEvaluated();
		if (profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1) {
			JsonNode error = item.get("error");
			if (error != null && !error.isNull()) {
				return Binding.rejected("SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED").diagnosed(diagnostic);
			}
		}

		String shortcode = ApifyJson.optionalText(item, "shortCode");
		if (shortcode == null) {
			return Binding.rejected("APIFY_RESULT_SHAPE_INVALID").diagnosed(diagnostic);
		}
		String returnedUrl = ApifyJson.optionalText(item, "url");
		if (profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1
				&& returnedUrl == null) {
			return Binding.rejected("APIFY_RESULT_SHAPE_INVALID").diagnosed(diagnostic);
		}
		String returnedInputUrl = ApifyJson.optionalText(item, "inputUrl");
		if (!target.shortcode().equals(shortcode)
				|| !bindsToRequestedTarget(returnedUrl, target.shortcode())
				|| !bindsToRequestedTarget(returnedInputUrl, target.shortcode())) {
			return Binding.rejected("SOURCE_TARGET_MISMATCH").diagnosed(diagnostic);
		}
		ResolvedType resolved = resolveContentType(
				ApifyJson.optionalText(item, "productType"), returnedUrl);
		String rawCaption = ApifyJson.optionalText(item, "caption");
		SourceDocument document;
		SourcePreviewObservation sourcePreview;
		try {
			String collectedAt = collectedAt();
			document = document(
					target, resolved.type(), rawCaption, run, configuration, profile, collectedAt);
			sourcePreview = sourcePreview(item, profile, collectedAt);
		}
		catch (IllegalArgumentException exception) {
			// Provider text the public contract cannot represent — an unpaired surrogate in the
			// caption is the reachable case — is a malformed provider result, not an internal
			// defect. Letting it escape as an unchecked failure would bypass the approved stage
			// tuple entirely and skip this request's observations.
			return Binding.rejected("APIFY_RESULT_SHAPE_INVALID").diagnosed(diagnostic);
		}
		return new Binding(
				ProviderOutcomes.succeededWithWarnings(
						resolved.conflictWarning()
								? List.of(PreviewContract.WARNING_RESOLVED_TYPE_CONFLICT)
								: List.of()),
				document,
				sourcePreview, diagnostic);
	}

	private static ProviderErrorDiagnostic shapeDiagnostic(CaptionAcquisitionProfile profile) {
		return profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1
				? diagnostic(ProviderErrorCode.NONE, ProviderErrorParse.INVALID_SHAPE)
				: ProviderErrorDiagnostic.notEvaluated();
	}

	/** The response is already capped; count UTF-8 bytes without allocating or retaining raw text. */
	private static ProviderErrorDiagnostic classifyError(JsonNode error) {
		if (error == null || error.isNull()) {
			return diagnostic(ProviderErrorCode.NONE, ProviderErrorParse.ABSENT);
		}
		String value = error.stringValue(); // strict projection/type validation has already passed
		int bytes = 0;
		for (int index = 0; index < value.length(); index++) {
			char unit = value.charAt(index);
			int width;
			if (Character.isHighSurrogate(unit)) {
				if (++index == value.length() || !Character.isLowSurrogate(value.charAt(index))) {
					return diagnostic(ProviderErrorCode.NONE, ProviderErrorParse.INVALID_SHAPE);
				}
				width = 4;
			}
			else if (Character.isLowSurrogate(unit)) {
				return diagnostic(ProviderErrorCode.NONE, ProviderErrorParse.INVALID_SHAPE);
			}
			else { width = unit <= 0x7f ? 1 : unit <= 0x7ff ? 2 : 3; }
			bytes = Math.min(65, bytes + width);
		}
		if (bytes > 64) return diagnostic(ProviderErrorCode.NONE, ProviderErrorParse.LIMIT_EXCEEDED);
		if (value.isEmpty()) return diagnostic(ProviderErrorCode.NONE, ProviderErrorParse.EMPTY);
		if (value.equals("restricted_page")) {
			return diagnostic(ProviderErrorCode.RESTRICTED_PAGE, ProviderErrorParse.CLASSIFIED);
		}
        if (value.equals("not_found")) {
            return diagnostic(ProviderErrorCode.NOT_FOUND, ProviderErrorParse.CLASSIFIED);
        }
		return diagnostic(ProviderErrorCode.UNKNOWN, ProviderErrorParse.UNRECOGNIZED);
	}

	private static ProviderErrorDiagnostic diagnostic(ProviderErrorCode code, ProviderErrorParse parse) {
		return new ProviderErrorDiagnostic(code, parse);
	}

	private SourceDocument document(
			NormalizedInstagramUrl target,
			ResolvedContentType resolvedType,
			String rawCaption,
			RunSnapshot run,
			ApifyConfiguration configuration,
			CaptionAcquisitionProfile profile,
			String collectedAt) {
		Caption caption = Caption.fromRawText(rawCaption);
		return new SourceDocument(
				target.normalizedUrl(),
				target.shortcode(),
				resolvedType,
				caption,
				Coverage.forCaption(caption),
				provenance(run, configuration, profile, collectedAt));
	}

	private Provenance provenance(
			RunSnapshot run,
			ApifyConfiguration configuration,
			CaptionAcquisitionProfile profile,
			String collectedAt) {
		return new Provenance(
				ApifyProtocol.ACQUISITION_METHOD,
				ApifyProtocol.PROVIDER_ID,
				configuration.providerBuild(),
				run.buildNumber(),
				ApifyProtocol.profileVersion(profile),
				collectedAt);
	}

	private String collectedAt() {
		Instant observed = this.clock.instant().truncatedTo(ChronoUnit.MILLIS);
		return COLLECTED_AT_FORMATTER.format(observed);
	}

	private static SourcePreviewObservation sourcePreview(
			JsonNode item,
			CaptionAcquisitionProfile profile,
			String collectedAt) {
		if (profile != CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2
				&& profile != CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1) {
			return null;
		}
		JsonNode previewNode = item.get("displayUrl");
		if (previewNode == null || !previewNode.isString()) {
			return null;
		}
		String rawUrl = previewNode.stringValue();
		try {
			return new SourcePreviewObservation(rawUrl, collectedAt);
		}
		catch (IllegalArgumentException rejectedPreview) {
			return null;
		}
	}

	private static Binding requireExactlyOneItem(JsonNode root) {
		if (!root.isArray()) {
			return Binding.rejected("APIFY_RESULT_SHAPE_INVALID");
		}
		if (root.size() == 0) {
			return Binding.rejected("APIFY_RESULT_EMPTY");
		}
		if (root.size() != 1) {
			return Binding.rejected("APIFY_RESULT_FANOUT");
		}
		return null;
	}

	/**
	 * Rejects any item carrying a property outside the approved projection, or a value that is not
	 * a string or null, so undocumented provider fields are never deserialized or retained.
	 */
	private static boolean isStrictlyProjectedItem(
			JsonNode item, CaptionAcquisitionProfile profile) {
        return projectedItem(item, profile, false);
    }

    static boolean privateCaptureEligible(JsonNode root, CaptionAcquisitionProfile profile) {
        return profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1
                && root != null && root.isArray() && root.size() == 1
                && projectedItem(root.get(0), profile, true);
    }

    private static boolean projectedItem(JsonNode item, CaptionAcquisitionProfile profile, boolean diagnosticOnly) {
		if (!item.isObject()) {
			return false;
		}
		Iterator<String> names = item.propertyNames().iterator();
		while (names.hasNext()) {
			if (!ApifyProtocol.datasetFieldNames(profile).contains(names.next())) {
				return false;
			}
		}
		Iterator<java.util.Map.Entry<String, JsonNode>> fields = item.properties().iterator();
		while (fields.hasNext()) {
			java.util.Map.Entry<String, JsonNode> field = fields.next();
			JsonNode value = field.getValue();
            if (profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1
                    && (field.getKey().equals("errorDescription") || field.getKey().equals("requestErrorMessages")
                    || (diagnosticOnly && field.getKey().equals("error")))) continue;
			if ((profile == CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2
					|| profile == CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1)
					&& "displayUrl".equals(field.getKey())) {
				continue;
			}
			if (!value.isString() && !value.isNull()) {
				return false;
			}
		}
		return true;
	}

	/**
	 * An absent URL binds by shortcode alone; a present one must be an absolute HTTPS Instagram
	 * direct-path URL on the default port with no userinfo, query, fragment or percent-encoding,
	 * addressing the same shortcode.
	 */
	private static boolean bindsToRequestedTarget(String candidate, String expectedShortcode) {
		if (candidate == null) {
			return true;
		}
		try {
			URI uri = new URI(candidate);
			if (!uri.isAbsolute() || uri.isOpaque() || !"https".equalsIgnoreCase(uri.getScheme())
					|| uri.getRawUserInfo() != null || uri.getRawQuery() != null
					|| uri.getRawFragment() != null) {
				return false;
			}
			String host = uri.getHost();
			if (host == null
					|| !PreviewContract.ALLOWED_INSTAGRAM_HOSTS.contains(host.toLowerCase(Locale.ROOT))
					|| (uri.getPort() != -1 && uri.getPort() != 443)) {
				return false;
			}
			String rawPath = uri.getRawPath();
			if (rawPath == null || rawPath.indexOf('%') >= 0) {
				return false;
			}
			Matcher matcher = ApifyProtocol.RETURNED_DIRECT_PATH.matcher(rawPath);
			return matcher.matches() && expectedShortcode.equals(matcher.group(2));
		}
		catch (Exception exception) {
			return false;
		}
	}

	/**
	 * {@code productType} is the authoritative discriminator; the returned route is only a fallback
	 * for an absent or unrecognized product type. A known post type combined with a Reel route is
	 * the one contradiction that yields {@code UNKNOWN} plus a conflict warning.
	 */
	private static ResolvedType resolveContentType(String productType, String returnedUrl) {
		String returnedRoute = returnedRoute(returnedUrl);
		if ("clips".equals(productType)) {
			return new ResolvedType(ResolvedContentType.REEL, false);
		}
		if ("feed".equals(productType) || "carousel_container".equals(productType)) {
			boolean conflict = isReelRoute(returnedRoute);
			return new ResolvedType(
					conflict ? ResolvedContentType.UNKNOWN : ResolvedContentType.POST, conflict);
		}
		if (isReelRoute(returnedRoute)) {
			return new ResolvedType(ResolvedContentType.REEL, false);
		}
		return new ResolvedType(ResolvedContentType.UNKNOWN, false);
	}

	private static boolean isReelRoute(String returnedRoute) {
		return "reel".equals(returnedRoute) || "reels".equals(returnedRoute);
	}

	private static String returnedRoute(String returnedUrl) {
		if (returnedUrl == null) {
			return null;
		}
		try {
			Matcher matcher = ApifyProtocol.RETURNED_DIRECT_PATH
				.matcher(URI.create(returnedUrl).getRawPath());
			return matcher.matches() ? matcher.group(1) : null;
		}
		catch (IllegalArgumentException exception) {
			return null;
		}
	}

	private record ResolvedType(ResolvedContentType type, boolean conflictWarning) {
	}
}
