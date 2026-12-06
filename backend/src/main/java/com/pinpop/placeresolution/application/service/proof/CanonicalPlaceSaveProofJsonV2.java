package com.pinpop.placeresolution.application.service.proof;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;

/** Dependency-free exact plaintext-v2 projection and strict slice parser. */
final class CanonicalPlaceSaveProofJsonV2 {

	private static final String OUTPUT_CONTEXT = "pinpop.source-context.output.v1";

	private static final String CONTRACT_CONTEXT =
			"pinpop.source-context.extraction-contract.v1";

	private static final List<String> SNAPSHOT_KEYS = List.of(
			"schemaVersion", "extraction", "contextExtraction", "collectionContext",
			"sourcePresentation", "sharedPlaceClaims", "placeContexts");

	private static final List<String> ROOT_KEYS = List.of(
			"v", "purpose", "resolutionSchemaVersion", "requestId", "issuedAt",
			"expiresAt", "providerSnapshotObservedAt", "snapshotRevision", "source",
			"sourceContentSha256", "extraction", "extractionOutputSha256",
			"contextExtraction", "collectionContext", "sourcePresentation",
			"sharedPlaceClaims", "placeContexts", "candidates");

	private static final List<String> EXTRACTION_KEYS = List.of(
			"modelId", "profileVersion", "policyVersion", "promptSha256",
			"schemaSha256", "mapperContractVersion");

	private static final List<String> SOURCE_KEYS = List.of(
			"normalizedUrl", "platform", "resolvedContentType", "previewObservation");

	private static final List<String> PREVIEW_KEYS = List.of(
			"url", "observedAt", "retentionClass");

	private static final List<String> CONTEXT_KEYS = List.of(
			"placeContextId", "placeOrdinal", "identityContext", "placeContext");

	private static final List<String> IDENTITY_KEYS = List.of(
			"placeName", "branchHint", "regionHint", "addressHint", "contextHint");

	private static final List<String> FIELD_KEYS = List.of(
			"value", "evidenceRef", "warningCodes");

	private static final List<String> CONTEXT_EXTRACTION_KEYS = List.of(
			"status", "reasonCode", "retryable", "warningCodes", "counts");

	private static final List<String> COUNTS_KEYS = List.of(
			"rawPlaceItemCount", "namedPlaceCount", "duplicatePlaceCount",
			"evidenceMismatchFieldCount");

	private static final List<String> COLLECTION_KEYS = List.of(
			"regionText", "declaredPlaceCount", "multiPlaceIntent");

	private static final List<String> SOURCE_PRESENTATION_KEYS = List.of(
			"status", "title", "tags");

	private static final List<String> TITLE_KEYS = List.of("value", "evidenceRefs");

	private static final List<String> TAG_KEYS = List.of("type", "text", "evidenceRef");

	private static final List<String> SHARED_CLAIM_KEYS = List.of(
			"attributeType", "text", "evidenceRef");

	private static final List<String> PLACE_CONTEXT_KEYS = List.of(
			"status", "summary", "keywords", "mentionedItems", "businessHours");

	private static final List<String> SUMMARY_KEYS = List.of("text", "evidenceRefs");

	private static final List<String> TEXT_EVIDENCE_KEYS = List.of("text", "evidenceRef");

	private static final List<String> MENTIONED_ITEM_KEYS = List.of(
			"type", "text", "evidenceRef");

	private static final List<String> EVIDENCE_REF_KEYS = List.of(
			"channel", "startCodePoint", "endCodePoint");

	private static final List<String> CANDIDATE_KEYS = List.of(
			"placeContextId", "candidateId", "provider", "providerPlaceId",
			"placeName", "categoryName", "categoryGroupCode", "categoryGroupName",
			"phone", "addressName", "roadAddressName", "longitude", "latitude",
			"placeUrl", "providerRank", "regionMatch");

	private CanonicalPlaceSaveProofJsonV2() {
	}

	static PlaceSaveProofClaimsV2 fromInput(
			PlaceSaveProofClaimsV2.Input input, long issuedAt, long expiresAt) {
		String canonicalOutput = input.digests().canonicalOutputJson();
		Map<String, String> snapshot = object(canonicalOutput, SNAPSHOT_KEYS);
		validateSnapshot(canonicalOutput);
		if (!"source-context-snapshot.v1".equals(string(snapshot.get("schemaVersion")))) {
			throw invalid();
		}
		byte[] contract = contractDigest(snapshot.get("extraction"));
		if (!Arrays.equals(contract, input.digests().extractionContractSha256())
				|| !Arrays.equals(outputDigest(canonicalOutput),
						input.digests().extractionOutputSha256())) {
			throw invalid();
		}
		return new PlaceSaveProofClaimsV2(
				PlaceSaveProofV2Contract.VERSION,
				PlaceSaveProofContract.PURPOSE,
				PlaceSaveProofV2Contract.RESOLUTION_SCHEMA_VERSION,
				input.requestId(), issuedAt, expiresAt, issuedAt,
				PlaceSaveProofContract.SNAPSHOT_REVISION, input.source(),
				input.digests().sourceContentSha256(), contract,
				input.digests().extractionOutputSha256(), canonicalOutput,
				contextIdentities(snapshot.get("placeContexts")), input.candidates());
	}

	static byte[] serialize(PlaceSaveProofClaimsV2 claims) {
		Map<String, String> snapshot = object(claims.canonicalOutputJson(), SNAPSHOT_KEYS);
		validateSnapshot(claims.canonicalOutputJson());
		StringBuilder json = new StringBuilder(4_096);
		json.append("{\"v\":").append(claims.v())
				.append(",\"purpose\":").append(quote(claims.purpose()))
				.append(",\"resolutionSchemaVersion\":")
				.append(quote(claims.resolutionSchemaVersion()))
				.append(",\"requestId\":").append(quote(claims.requestId()))
				.append(",\"issuedAt\":").append(claims.issuedAt())
				.append(",\"expiresAt\":").append(claims.expiresAt())
				.append(",\"providerSnapshotObservedAt\":")
				.append(claims.providerSnapshotObservedAt())
				.append(",\"snapshotRevision\":").append(claims.snapshotRevision())
				.append(",\"source\":").append(source(claims.source()))
				.append(",\"sourceContentSha256\":")
				.append(quote(HexFormat.of().formatHex(claims.sourceContentSha256())))
				.append(",\"extraction\":").append(snapshot.get("extraction"))
				.append(",\"extractionOutputSha256\":")
				.append(quote(HexFormat.of().formatHex(claims.extractionOutputSha256())))
				.append(",\"contextExtraction\":")
				.append(snapshot.get("contextExtraction"))
				.append(",\"collectionContext\":").append(snapshot.get("collectionContext"))
				.append(",\"sourcePresentation\":").append(snapshot.get("sourcePresentation"))
				.append(",\"sharedPlaceClaims\":").append(snapshot.get("sharedPlaceClaims"))
				.append(",\"placeContexts\":").append(snapshot.get("placeContexts"))
				.append(",\"candidates\":[");
		for (int index = 0; index < claims.candidates().size(); index++) {
			if (index > 0) {
				json.append(',');
			}
			json.append(candidate(claims.candidates().get(index)));
		}
		json.append("]}");
		byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
		if (bytes.length > PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) {
			throw new PayloadTooLargeException();
		}
		return bytes;
	}

	static PlaceSaveProofClaimsV2 parse(byte[] plaintext) throws InvalidPayloadException {
		if (plaintext.length > PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) {
			throw new InvalidPayloadException();
		}
		try {
			String json = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(plaintext)).toString();
			Map<String, String> root = object(json, ROOT_KEYS);
			Map<String, String> extraction = object(root.get("extraction"), EXTRACTION_KEYS);
			String canonicalOutput = "{\"schemaVersion\":\"source-context-snapshot.v1\""
					+ ",\"extraction\":" + root.get("extraction")
					+ ",\"contextExtraction\":" + root.get("contextExtraction")
					+ ",\"collectionContext\":" + root.get("collectionContext")
					+ ",\"sourcePresentation\":" + root.get("sourcePresentation")
					+ ",\"sharedPlaceClaims\":" + root.get("sharedPlaceClaims")
					+ ",\"placeContexts\":" + root.get("placeContexts") + "}";
			validateSnapshot(canonicalOutput);
			byte[] output = hex(root.get("extractionOutputSha256"));
			if (!Arrays.equals(output, outputDigest(canonicalOutput))) {
				throw invalid();
			}
			byte[] contract = contractDigest(extraction);
			PlaceSaveProofClaimsV2 parsed = new PlaceSaveProofClaimsV2(
					integer(root.get("v")), string(root.get("purpose")),
					string(root.get("resolutionSchemaVersion")),
					string(root.get("requestId")), number(root.get("issuedAt")),
					number(root.get("expiresAt")),
					number(root.get("providerSnapshotObservedAt")),
					integer(root.get("snapshotRevision")), parseSource(root.get("source")),
					hex(root.get("sourceContentSha256")), contract, output,
					canonicalOutput, contextIdentities(root.get("placeContexts")),
					parseCandidates(root.get("candidates")));
			byte[] canonical = serialize(parsed);
			if (!Arrays.equals(plaintext, canonical)) {
				throw invalid();
			}
			return parsed;
		}
		catch (CharacterCodingException | IllegalArgumentException exception) {
			throw new InvalidPayloadException();
		}
	}

	static byte[] outputDigest(String canonicalOutputJson) {
		return sha256(slots(List.of(OUTPUT_CONTEXT, canonicalOutputJson)));
	}

	static byte[] contractDigest(String extractionJson) {
		return contractDigest(object(extractionJson, EXTRACTION_KEYS));
	}

	static byte[] contractDigestFromCanonical(String canonicalOutputJson) {
		return contractDigest(object(canonicalOutputJson, SNAPSHOT_KEYS).get("extraction"));
	}

	private static byte[] contractDigest(Map<String, String> extraction) {
		return sha256(slots(List.of(
				CONTRACT_CONTEXT,
				string(extraction.get("modelId")),
				string(extraction.get("profileVersion")),
				string(extraction.get("policyVersion")),
				string(extraction.get("promptSha256")),
				string(extraction.get("schemaSha256")),
				string(extraction.get("mapperContractVersion")))));
	}

	private static void validateSnapshot(String canonicalOutput) {
		Map<String, String> root = object(canonicalOutput, SNAPSHOT_KEYS);
		Map<String, String> extraction = object(root.get("extraction"), EXTRACTION_KEYS);
		SourceContextSnapshot.Extraction parsedExtraction =
				new SourceContextSnapshot.Extraction(
						string(extraction.get("modelId")),
						string(extraction.get("profileVersion")),
						string(extraction.get("policyVersion")),
						string(extraction.get("promptSha256")),
						string(extraction.get("schemaSha256")),
						string(extraction.get("mapperContractVersion")));
		Map<String, String> context = object(
				root.get("contextExtraction"), CONTEXT_EXTRACTION_KEYS);
		Map<String, String> counts = object(context.get("counts"), COUNTS_KEYS);
		SourceContextSnapshot.ContextExtraction parsedContext =
				new SourceContextSnapshot.ContextExtraction(
						ContextExtractionStatus.valueOf(string(context.get("status"))),
						nullableString(context.get("reasonCode")),
						bool(context.get("retryable")),
						stringList(context.get("warningCodes")),
						new ContextExtractionCounts(
								integer(counts.get("rawPlaceItemCount")),
								integer(counts.get("namedPlaceCount")),
								integer(counts.get("duplicatePlaceCount")),
								integer(counts.get("evidenceMismatchFieldCount"))));
		Map<String, String> collection = object(
				root.get("collectionContext"), COLLECTION_KEYS);
		SourceContextSnapshot.Collection parsedCollection =
				new SourceContextSnapshot.Collection(
						stringField(collection.get("regionText")),
						integerField(collection.get("declaredPlaceCount")),
						booleanField(collection.get("multiPlaceIntent")));
		SourceContextSnapshot.SourcePresentation presentation =
				parseSourcePresentation(root.get("sourcePresentation"));
		List<SourceContextSnapshot.SharedPlaceClaim> claims = new ArrayList<>();
		for (String item : array(root.get("sharedPlaceClaims"))) {
			Map<String, String> claim = object(item, SHARED_CLAIM_KEYS);
			claims.add(new SourceContextSnapshot.SharedPlaceClaim(
					SourceContextSnapshot.SharedAttributeType.valueOf(
							string(claim.get("attributeType"))),
					string(claim.get("text")), evidenceRef(claim.get("evidenceRef"))));
		}
		List<SourceContextSnapshot.Place> places = new ArrayList<>();
		for (String item : array(root.get("placeContexts"))) {
			Map<String, String> place = object(item, CONTEXT_KEYS);
			places.add(new SourceContextSnapshot.Place(
					string(place.get("placeContextId")),
					integer(place.get("placeOrdinal")),
					identityContext(place.get("identityContext")),
					placeContext(place.get("placeContext"))));
		}
		new SourceContextSnapshot(
				string(root.get("schemaVersion")), parsedExtraction, parsedContext,
				parsedCollection, presentation, claims, places);
	}

	private static SourceContextSnapshot.SourcePresentation parseSourcePresentation(
			String value) {
		Map<String, String> presentation = object(value, SOURCE_PRESENTATION_KEYS);
		Map<String, String> title = object(presentation.get("title"), TITLE_KEYS);
		List<CaptionEvidenceRef> titleRefs = evidenceRefs(title.get("evidenceRefs"));
		List<SourceContextSnapshot.Tag> tags = new ArrayList<>();
		for (String item : array(presentation.get("tags"))) {
			Map<String, String> tag = object(item, TAG_KEYS);
			tags.add(new SourceContextSnapshot.Tag(
					SourceContextSnapshot.TagType.valueOf(string(tag.get("type"))),
					string(tag.get("text")), evidenceRef(tag.get("evidenceRef"))));
		}
		return new SourceContextSnapshot.SourcePresentation(
				SourceContextSnapshot.SourcePresentationStatus.valueOf(
						string(presentation.get("status"))),
				new SourceContextSnapshot.Title(
						nullableString(title.get("value")), titleRefs), tags);
	}

	private static SourceContextSnapshot.IdentityContext identityContext(String value) {
		Map<String, String> identity = object(value, IDENTITY_KEYS);
		return new SourceContextSnapshot.IdentityContext(
				stringField(identity.get("placeName")),
				stringField(identity.get("branchHint")),
				stringField(identity.get("regionHint")),
				stringField(identity.get("addressHint")),
				stringField(identity.get("contextHint")));
	}

	private static SourceContextSnapshot.PlaceContextDetails placeContext(String value) {
		Map<String, String> context = object(value, PLACE_CONTEXT_KEYS);
		SourceContextSnapshot.Summary summary = null;
		if (!"null".equals(context.get("summary"))) {
			Map<String, String> item = object(context.get("summary"), SUMMARY_KEYS);
			summary = new SourceContextSnapshot.Summary(
					string(item.get("text")), evidenceRefs(item.get("evidenceRefs")));
		}
		List<SourceContextSnapshot.Keyword> keywords = new ArrayList<>();
		for (String item : array(context.get("keywords"))) {
			Map<String, String> keyword = object(item, TEXT_EVIDENCE_KEYS);
			keywords.add(new SourceContextSnapshot.Keyword(
					string(keyword.get("text")), evidenceRef(keyword.get("evidenceRef"))));
		}
		List<SourceContextSnapshot.MentionedItem> mentionedItems = new ArrayList<>();
		for (String item : array(context.get("mentionedItems"))) {
			Map<String, String> mentioned = object(item, MENTIONED_ITEM_KEYS);
			mentionedItems.add(new SourceContextSnapshot.MentionedItem(
					SourceContextSnapshot.MentionedItemType.valueOf(
							string(mentioned.get("type"))),
					string(mentioned.get("text")),
					evidenceRef(mentioned.get("evidenceRef"))));
		}
		List<SourceContextSnapshot.BusinessHour> hours = new ArrayList<>();
		for (String item : array(context.get("businessHours"))) {
			Map<String, String> hour = object(item, TEXT_EVIDENCE_KEYS);
			hours.add(new SourceContextSnapshot.BusinessHour(
					string(hour.get("text")), evidenceRef(hour.get("evidenceRef"))));
		}
		return new SourceContextSnapshot.PlaceContextDetails(
				SourceContextSnapshot.PlaceContextStatus.valueOf(
						string(context.get("status"))),
				summary, keywords, mentionedItems, hours);
	}

	private static SourceContextField stringField(String value) {
		Map<String, String> field = object(value, FIELD_KEYS);
		return new SourceContextField(
				nullableString(field.get("value")),
				nullableEvidenceRef(field.get("evidenceRef")),
				stringList(field.get("warningCodes")));
	}

	private static SourceContextSnapshot.IntegerField integerField(String value) {
		Map<String, String> field = object(value, FIELD_KEYS);
		return new SourceContextSnapshot.IntegerField(
				nullableInteger(field.get("value")),
				nullableEvidenceRef(field.get("evidenceRef")),
				stringList(field.get("warningCodes")));
	}

	private static SourceContextSnapshot.BooleanField booleanField(String value) {
		Map<String, String> field = object(value, FIELD_KEYS);
		return new SourceContextSnapshot.BooleanField(
				nullableBoolean(field.get("value")),
				nullableEvidenceRef(field.get("evidenceRef")),
				stringList(field.get("warningCodes")));
	}

	private static List<CaptionEvidenceRef> evidenceRefs(String value) {
		return array(value).stream().map(CanonicalPlaceSaveProofJsonV2::evidenceRef).toList();
	}

	private static CaptionEvidenceRef nullableEvidenceRef(String value) {
		return "null".equals(value) ? null : evidenceRef(value);
	}

	private static CaptionEvidenceRef evidenceRef(String value) {
		Map<String, String> evidence = object(value, EVIDENCE_REF_KEYS);
		return new CaptionEvidenceRef(
				EvidenceChannel.valueOf(string(evidence.get("channel"))),
				integer(evidence.get("startCodePoint")),
				integer(evidence.get("endCodePoint")));
	}

	private static List<String> stringList(String value) {
		return array(value).stream().map(CanonicalPlaceSaveProofJsonV2::string).toList();
	}

	private static String nullableString(String raw) {
		return "null".equals(raw) ? null : string(raw);
	}

	private static Integer nullableInteger(String raw) {
		return "null".equals(raw) ? null : integer(raw);
	}

	private static Boolean nullableBoolean(String raw) {
		return "null".equals(raw) ? null : bool(raw);
	}

	private static boolean bool(String raw) {
		if ("true".equals(raw)) {
			return true;
		}
		if ("false".equals(raw)) {
			return false;
		}
		throw invalid();
	}

	static List<PlaceSaveProofClaimsV2.ContextIdentity> contextIdentities(
			String value) {
		List<String> items = array(value);
		if (items.isEmpty() || items.size() > 10) {
			throw invalid();
		}
		List<PlaceSaveProofClaimsV2.ContextIdentity> contexts = new ArrayList<>();
		for (String item : items) {
			Map<String, String> context = object(item, CONTEXT_KEYS);
			Map<String, String> identity = object(context.get("identityContext"), IDENTITY_KEYS);
			Map<String, String> placeName = object(identity.get("placeName"), FIELD_KEYS);
			contexts.add(new PlaceSaveProofClaimsV2.ContextIdentity(
					string(context.get("placeContextId")),
					integer(context.get("placeOrdinal")),
					string(placeName.get("value"))));
		}
		return List.copyOf(contexts);
	}

	static PlaceSaveProofClaims.Source parseSource(String value) {
		Map<String, String> source = object(value, SOURCE_KEYS);
		PlaceSaveProofClaims.PreviewObservation preview = null;
		if (!"null".equals(source.get("previewObservation"))) {
			Map<String, String> item = object(source.get("previewObservation"), PREVIEW_KEYS);
			preview = new PlaceSaveProofClaims.PreviewObservation(
					string(item.get("url")), number(item.get("observedAt")),
					string(item.get("retentionClass")));
		}
		return new PlaceSaveProofClaims.Source(
				string(source.get("normalizedUrl")), string(source.get("platform")),
				string(source.get("resolvedContentType")), preview);
	}

	static List<PlaceSaveProofClaimsV2.Candidate> parseCandidates(String value) {
		List<String> items = array(value);
		if (items.isEmpty() || items.size() > PlaceSaveProofContract.MAX_CANDIDATES) {
			throw invalid();
		}
		List<PlaceSaveProofClaimsV2.Candidate> candidates = new ArrayList<>();
		for (String item : items) {
			Map<String, String> fields = object(item, CANDIDATE_KEYS);
			candidates.add(new PlaceSaveProofClaimsV2.Candidate(
					string(fields.get("placeContextId")), string(fields.get("candidateId")),
					string(fields.get("provider")), string(fields.get("providerPlaceId")),
					string(fields.get("placeName")), nullableString(fields.get("categoryName")),
					nullableString(fields.get("categoryGroupCode")),
					nullableString(fields.get("categoryGroupName")),
					nullableString(fields.get("phone")),
					nullableString(fields.get("addressName")),
					nullableString(fields.get("roadAddressName")),
					new BigDecimal(string(fields.get("longitude"))),
					new BigDecimal(string(fields.get("latitude"))),
					string(fields.get("placeUrl")), integer(fields.get("providerRank")),
					string(fields.get("regionMatch"))));
		}
		return List.copyOf(candidates);
	}

	static String source(PlaceSaveProofClaims.Source source) {
		String preview = "null";
		if (source.previewObservation() != null) {
			preview = "{\"url\":" + quote(source.previewObservation().url())
					+ ",\"observedAt\":" + source.previewObservation().observedAt()
					+ ",\"retentionClass\":"
					+ quote(source.previewObservation().retentionClass()) + "}";
		}
		return "{\"normalizedUrl\":" + quote(source.normalizedUrl())
				+ ",\"platform\":" + quote(source.platform())
				+ ",\"resolvedContentType\":" + quote(source.resolvedContentType())
				+ ",\"previewObservation\":" + preview + "}";
	}

	static String candidate(PlaceSaveProofClaimsV2.Candidate candidate) {
		return "{\"placeContextId\":" + quote(candidate.placeContextId())
				+ ",\"candidateId\":" + quote(candidate.candidateId())
				+ ",\"provider\":" + quote(candidate.provider())
				+ ",\"providerPlaceId\":" + quote(candidate.providerPlaceId())
				+ ",\"placeName\":" + quote(candidate.placeName())
				+ ",\"categoryName\":" + nullable(candidate.categoryName())
				+ ",\"categoryGroupCode\":" + nullable(candidate.categoryGroupCode())
				+ ",\"categoryGroupName\":" + nullable(candidate.categoryGroupName())
				+ ",\"phone\":" + nullable(candidate.phone())
				+ ",\"addressName\":" + nullable(candidate.addressName())
				+ ",\"roadAddressName\":" + nullable(candidate.roadAddressName())
				+ ",\"longitude\":" + quote(coordinate(candidate.longitude()))
				+ ",\"latitude\":" + quote(coordinate(candidate.latitude()))
				+ ",\"placeUrl\":" + quote(candidate.placeUrl())
				+ ",\"providerRank\":" + candidate.providerRank()
				+ ",\"regionMatch\":" + quote(candidate.regionMatch()) + "}";
	}

	private static String nullable(String value) {
		return value == null ? "null" : quote(value);
	}

	private static String coordinate(BigDecimal value) {
		try {
			return value.setScale(15, RoundingMode.UNNECESSARY).toPlainString();
		}
		catch (ArithmeticException exception) {
			throw invalid();
		}
	}

	static byte[] hex(String raw) {
		String value = string(raw);
		if (!value.matches("[0-9a-f]{64}")) {
			throw invalid();
		}
		return HexFormat.of().parseHex(value);
	}

	static int integer(String raw) {
		long value = number(raw);
		if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
			throw invalid();
		}
		return (int) value;
	}

	static long number(String raw) {
		if (raw == null || !raw.matches("0|-?[1-9][0-9]*")) {
			throw invalid();
		}
		return Long.parseLong(raw);
	}

	static String string(String raw) {
		if (raw == null || raw.length() < 2 || raw.charAt(0) != '"'
				|| raw.charAt(raw.length() - 1) != '"') {
			throw invalid();
		}
		StringBuilder value = new StringBuilder();
		for (int index = 1; index < raw.length() - 1; index++) {
			char current = raw.charAt(index);
			if (current < 0x20) {
				throw invalid();
			}
			if (current != '\\') {
				value.append(current);
				continue;
			}
			if (++index >= raw.length() - 1) {
				throw invalid();
			}
			char escaped = raw.charAt(index);
			switch (escaped) {
				case '"', '\\' -> value.append(escaped);
				case 'b' -> value.append('\b');
				case 't' -> value.append('\t');
				case 'n' -> value.append('\n');
				case 'f' -> value.append('\f');
				case 'r' -> value.append('\r');
				case 'u' -> {
					if (index + 4 >= raw.length()) {
						throw invalid();
					}
					String digits = raw.substring(index + 1, index + 5);
					if (!digits.matches("[0-9a-f]{4}")) {
						throw invalid();
					}
					char decoded = (char) Integer.parseInt(digits, 16);
					if (decoded >= 0x20 || decoded == '\b' || decoded == '\t'
							|| decoded == '\n' || decoded == '\f' || decoded == '\r') {
						throw invalid();
					}
					value.append(decoded);
					index += 4;
				}
				default -> throw invalid();
			}
		}
		String decoded = value.toString();
		PlaceSaveProofContract.requireWellFormedUnicode(decoded);
		if (!quote(decoded).equals(raw)) {
			throw invalid();
		}
		return decoded;
	}

	static String quote(String value) {
		PlaceSaveProofContract.requireWellFormedUnicode(value);
		StringBuilder escaped = new StringBuilder(value.length() + 2).append('"');
		for (int index = 0; index < value.length(); ) {
			int codePoint = value.codePointAt(index);
			index += Character.charCount(codePoint);
			switch (codePoint) {
				case '"' -> escaped.append("\\\"");
				case '\\' -> escaped.append("\\\\");
				case '\b' -> escaped.append("\\b");
				case '\t' -> escaped.append("\\t");
				case '\n' -> escaped.append("\\n");
				case '\f' -> escaped.append("\\f");
				case '\r' -> escaped.append("\\r");
				default -> {
					if (codePoint < 0x20) {
						escaped.append(String.format("\\u%04x", codePoint));
					}
					else {
						escaped.appendCodePoint(codePoint);
					}
				}
			}
		}
		return escaped.append('"').toString();
	}

	static Map<String, String> object(String json, List<String> expectedKeys) {
		if (json == null || json.length() < 2 || json.charAt(0) != '{'
				|| json.charAt(json.length() - 1) != '}') {
			throw invalid();
		}
		Map<String, String> result = new LinkedHashMap<>();
		int index = 1;
		while (index < json.length() - 1) {
			int keyEnd = stringEnd(json, index);
			String key = string(json.substring(index, keyEnd));
			index = keyEnd;
			if (index >= json.length() - 1 || json.charAt(index++) != ':') {
				throw invalid();
			}
			int end = valueEnd(json, index);
			if (result.putIfAbsent(key, json.substring(index, end)) != null) {
				throw invalid();
			}
			index = end;
			if (index < json.length() - 1 && json.charAt(index++) != ',') {
				throw invalid();
			}
		}
		if (index != json.length() - 1
				|| !List.copyOf(result.keySet()).equals(expectedKeys)) {
			throw invalid();
		}
		return result;
	}

	private static List<String> array(String json) {
		if (json == null || json.length() < 2 || json.charAt(0) != '['
				|| json.charAt(json.length() - 1) != ']') {
			throw invalid();
		}
		List<String> result = new ArrayList<>();
		int index = 1;
		while (index < json.length() - 1) {
			int end = valueEnd(json, index);
			result.add(json.substring(index, end));
			index = end;
			if (index < json.length() - 1 && json.charAt(index++) != ',') {
				throw invalid();
			}
		}
		if (index != json.length() - 1) {
			throw invalid();
		}
		return List.copyOf(result);
	}

	private static int valueEnd(String json, int start) {
		if (start >= json.length()) {
			throw invalid();
		}
		char first = json.charAt(start);
		if (first == '"') {
			return stringEnd(json, start);
		}
		if (first == '{' || first == '[') {
			char open = first;
			char close = first == '{' ? '}' : ']';
			int depth = 0;
			for (int index = start; index < json.length(); index++) {
				char current = json.charAt(index);
				if (current == '"') {
					index = stringEnd(json, index) - 1;
				}
				else if (current == open) {
					depth++;
				}
				else if (current == close && --depth == 0) {
					return index + 1;
				}
			}
			throw invalid();
		}
		int index = start;
		while (index < json.length() && json.charAt(index) != ','
				&& json.charAt(index) != '}' && json.charAt(index) != ']') {
			char current = json.charAt(index);
			if (Character.isWhitespace(current) || current < 0x20) {
				throw invalid();
			}
			index++;
		}
		if (index == start) {
			throw invalid();
		}
		return index;
	}

	private static int stringEnd(String json, int start) {
		if (start >= json.length() || json.charAt(start) != '"') {
			throw invalid();
		}
		for (int index = start + 1; index < json.length(); index++) {
			char current = json.charAt(index);
			if (current == '\\') {
				index++;
			}
			else if (current == '"') {
				return index + 1;
			}
			else if (current < 0x20) {
				throw invalid();
			}
		}
		throw invalid();
	}

	private static byte[] slots(List<String> orderedSlots) {
		int size = 0;
		List<byte[]> encoded = new ArrayList<>(orderedSlots.size());
		for (String slot : orderedSlots) {
			if (slot == null) {
				encoded.add(null);
				size = Math.addExact(size, 1);
				continue;
			}
			byte[] value = slot.getBytes(StandardCharsets.UTF_8);
			encoded.add(value);
			size = Math.addExact(size, Math.addExact(1 + Integer.BYTES, value.length));
		}
		ByteBuffer bytes = ByteBuffer.allocate(size);
		for (byte[] value : encoded) {
			if (value == null) {
				bytes.put((byte) 0);
			}
			else {
				bytes.put((byte) 1).putInt(value.length).put(value);
			}
		}
		return bytes.array();
	}

	private static byte[] sha256(byte[] value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value);
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private static IllegalArgumentException invalid() {
		return new IllegalArgumentException("canonical proof-v2 JSON is invalid");
	}

	static final class InvalidPayloadException extends Exception {

		private static final long serialVersionUID = 1L;
	}

	static final class PayloadTooLargeException extends RuntimeException {

		private static final long serialVersionUID = 1L;
	}
}
