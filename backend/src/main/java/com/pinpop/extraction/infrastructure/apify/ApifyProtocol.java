package com.pinpop.extraction.infrastructure.apify;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.Provenance;

/**
 * Wire facts of the approved {@code apify-instagram-caption-v1} compatibility profile.
 *
 * <p>Every value here is an Approved-spec fact rather than a tuning knob; changing one is a
 * material replan, not a refactor.
 */
final class ApifyProtocol {

	static final String ACQUISITION_METHOD = "APIFY_ACTOR";
	static final String PROVIDER_ID = "apify/instagram-scraper";
	static final String ACQUISITION_PROFILE_VERSION = "apify-instagram-caption-v1";
	static final String SOURCE_PREVIEW_ACQUISITION_PROFILE_VERSION =
			"apify-instagram-caption-source-preview-v2";
	static final String PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION =
			"apify-instagram-caption-public-derived-cache-v1";
	static final Set<String> RESERVED_ACCESS_REASON_CODES = Set.of(
			"LOGIN_REQUIRED", "PRIVATE_CONTENT", "DELETED_CONTENT",
			"REGION_RESTRICTED", "CHALLENGE_REQUIRED", "POLICY_BLOCKED");

	static final URI PRODUCTION_BASE_URI = URI.create("https://api.apify.com/v2");

	static final String RUN_CREATE_PATH = "/acts/apify~instagram-scraper/runs";
	static final String RUN_PATH_PREFIX = "/actor-runs/";
	static final String ABORT_PATH_SUFFIX = "/abort";
	static final String DATASET_PATH_PREFIX = "/datasets/";
	static final String DATASET_ITEMS_PATH_SUFFIX = "/items";
	static final String KEY_VALUE_STORE_PATH_PREFIX = "/key-value-stores/";
	static final String REQUEST_QUEUE_PATH_PREFIX = "/request-queues/";

	static final int RESULTS_LIMIT = 1;
	static final String DATASET_LIMIT = "2";
	static final String ACTOR_TIMEOUT_SECONDS = "60";
	static final String ACQUISITION_WAIT_FOR_FINISH_SECONDS = "5";
	static final String CLEANUP_WAIT_FOR_FINISH_SECONDS = "2";
	static final String RESULTS_TYPE_POSTS = "posts";
	static final String RESULTS_TYPE_REELS = "reels";

	/**
	 * Approved dataset projection in the approved order. The outbound {@code fields} query value
	 * and the inbound strict-projection check are both derived from this one list so they cannot
	 * drift apart.
	 *
	 * <p>{@code type} is deliberately fetched and deliberately never read: the approved spec fixes
	 * the query string and separately forbids inferring {@code resolvedContentType} from
	 * {@code type}. Reading it would be the violation, not omitting it.
	 */
	static final List<String> DATASET_FIELDS =
			List.of("type", "shortCode", "caption", "url", "inputUrl", "productType");
	static final List<String> SOURCE_PREVIEW_DATASET_FIELDS =
			List.of("type", "shortCode", "caption", "url", "inputUrl", "productType", "displayUrl");
	static final List<String> PUBLIC_DERIVED_CACHE_DATASET_FIELDS =
			List.of("type", "shortCode", "caption", "url", "inputUrl", "productType",
					"displayUrl", "error", "errorDescription", "requestErrorMessages");

	static final String DATASET_FIELDS_QUERY_VALUE = String.join(",", DATASET_FIELDS);
	static final String SOURCE_PREVIEW_DATASET_FIELDS_QUERY_VALUE =
			String.join(",", SOURCE_PREVIEW_DATASET_FIELDS);
	static final String PUBLIC_DERIVED_CACHE_DATASET_FIELDS_QUERY_VALUE =
			String.join(",", PUBLIC_DERIVED_CACHE_DATASET_FIELDS);

	static final Set<String> DATASET_FIELD_NAMES = Set.copyOf(DATASET_FIELDS);
	static final Set<String> SOURCE_PREVIEW_DATASET_FIELD_NAMES =
			Set.copyOf(SOURCE_PREVIEW_DATASET_FIELDS);
	static final Set<String> PUBLIC_DERIVED_CACHE_DATASET_FIELD_NAMES =
			Set.copyOf(PUBLIC_DERIVED_CACHE_DATASET_FIELDS);

	static final Set<String> TERMINAL_RUN_STATUSES =
			Set.of("SUCCEEDED", "FAILED", "TIMED-OUT", "ABORTED");

	static final Set<String> KNOWN_RUN_STATUSES =
			Set.of("READY", "RUNNING", "TIMING-OUT", "ABORTING",
					"SUCCEEDED", "FAILED", "TIMED-OUT", "ABORTED");

	static final int RUN_RESPONSE_CAP_BYTES = 256 * 1024;
	static final int DATASET_RESPONSE_CAP_BYTES = 128 * 1024;
	static final int MAX_ACQUISITION_POLLS = 9;
	static final int MAX_CLEANUP_POLLS = 3;

	/** One initial attempt plus the single approved retry per failed delete call. */
	static final int MAX_DELETE_ATTEMPTS = 2;

	static final Duration ACQUISITION_DEADLINE = Duration.ofSeconds(75);
	static final Duration CLEANUP_DEADLINE = Duration.ofSeconds(20);
	static final Duration CREATE_TIMEOUT = Duration.ofSeconds(30);
	static final Duration CONTROL_TIMEOUT = Duration.ofSeconds(20);
	static final Duration CLEANUP_CALL_TIMEOUT = Duration.ofSeconds(5);

	static final Pattern PROVIDER_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	static final Pattern RETURNED_DIRECT_PATH =
			Pattern.compile("/(p|reel|reels)/([A-Za-z0-9_-]{5,64})/?");

	/**
	 * Provider identifiers are concatenated into outbound paths, so an identifier that fails this
	 * check must never reach a request builder.
	 */
	static boolean isValidProviderId(String candidate) {
		return candidate != null && PROVIDER_ID_PATTERN.matcher(candidate).matches();
	}

	static String profileVersion(CaptionAcquisitionProfile profile) {
		return switch (profile) {
			case CAPTION_ONLY_V1 -> ACQUISITION_PROFILE_VERSION;
			case CAPTION_WITH_SOURCE_PREVIEW_V2 -> SOURCE_PREVIEW_ACQUISITION_PROFILE_VERSION;
			case CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1 ->
					PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION;
		};
	}

	static List<String> datasetFields(CaptionAcquisitionProfile profile) {
		return switch (profile) {
			case CAPTION_ONLY_V1 -> DATASET_FIELDS;
			case CAPTION_WITH_SOURCE_PREVIEW_V2 -> SOURCE_PREVIEW_DATASET_FIELDS;
			case CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1 -> PUBLIC_DERIVED_CACHE_DATASET_FIELDS;
		};
	}

	static Set<String> datasetFieldNames(CaptionAcquisitionProfile profile) {
		return switch (profile) {
			case CAPTION_ONLY_V1 -> DATASET_FIELD_NAMES;
			case CAPTION_WITH_SOURCE_PREVIEW_V2 -> SOURCE_PREVIEW_DATASET_FIELD_NAMES;
			case CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1 ->
					PUBLIC_DERIVED_CACHE_DATASET_FIELD_NAMES;
		};
	}

	static void requireCompatibleProvenance(
			Provenance provenance, CaptionAcquisitionProfile profile) {
		if (!ACQUISITION_METHOD.equals(provenance.method())
				|| !PROVIDER_ID.equals(provenance.actorId())
				|| !profileVersion(profile).equals(provenance.profileVersion())) {
			throw new IllegalArgumentException(
					"adopted document provenance must match the Apify compatibility profile");
		}
	}

	private ApifyProtocol() {
	}
}
