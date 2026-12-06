package com.pinpop.placeresolution.infrastructure.context;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Exact framing, canonical JSON and SHA-256 identities for the v2 source-context seam. */
public final class SourceContextCanonicalizer {

	private static final String CONTENT_CONTEXT = "pinpop.source-caption.v1";

	private static final String CONTRACT_CONTEXT =
			"pinpop.source-context.extraction-contract.v1";

	private static final String OUTPUT_CONTEXT = "pinpop.source-context.output.v1";

	private static final byte NULL_MARKER = 0x00;

	private static final byte PRESENT_MARKER = 0x01;

	private final ObjectMapper mapper = JsonMapper.builder().build();

	public SourceContextDigests digests(String exactCaption, SourceContextSnapshot snapshot) {
		if (exactCaption == null || exactCaption.isEmpty()) {
			throw new IllegalArgumentException("exact Caption must be present");
		}
		if (snapshot == null) {
			throw new IllegalArgumentException("snapshot must be present");
		}
		if (SourceContextSnapshot.QUALITY_SCHEMA_VERSION.equals(snapshot.schemaVersion()))
			new SourceContextSnapshotValidatorV3().validate(exactCaption, snapshot);
		else new SourceContextSnapshotValidatorV2().validate(exactCaption, snapshot);
		String canonicalJson = canonicalJson(snapshot);
		SourceContextSnapshot.Extraction extraction = snapshot.extraction();
		return new SourceContextDigests(
				sha256(List.of(CONTENT_CONTEXT, exactCaption)),
				sha256(List.of(
						CONTRACT_CONTEXT,
						extraction.modelId(),
						extraction.profileVersion(),
						extraction.policyVersion(),
						extraction.promptSha256(),
						extraction.schemaSha256(),
						extraction.mapperContractVersion())),
				sha256(List.of(OUTPUT_CONTEXT, canonicalJson)),
				canonicalJson);
	}

	public String canonicalJson(SourceContextSnapshot snapshot) {
		Map<String, Object> root = linked();
		root.put("schemaVersion", snapshot.schemaVersion());
		root.put("extraction", extraction(snapshot.extraction()));
		root.put("contextExtraction", contextExtraction(snapshot.contextExtraction()));
		root.put("collectionContext", collection(snapshot.collectionContext()));
		root.put("sourcePresentation", sourcePresentation(snapshot.sourcePresentation()));
		root.put("sharedPlaceClaims", snapshot.sharedPlaceClaims().stream()
				.map(SourceContextCanonicalizer::sharedClaim).toList());
		root.put("placeContexts", snapshot.placeContexts().stream()
				.map(SourceContextCanonicalizer::place).toList());
		SourceContextJsonSize.validate(this.mapper.valueToTree(root));
		return this.mapper.writeValueAsString(root);
	}

	/** Strict versioned wire reader; compatibility defaults never accept v2 fields in v1. */
	public SourceContextSnapshot readSnapshot(tools.jackson.databind.JsonNode source, ObjectMapper strictMapper) {
		SourceContextJsonSize.validate(source);
		var root = (tools.jackson.databind.node.ObjectNode) source.deepCopy();
		boolean quality = SourceContextSnapshot.QUALITY_SCHEMA_VERSION.equals(root.path("schemaVersion").stringValue());
		if (!quality && !SourceContextSnapshot.SCHEMA_VERSION.equals(root.path("schemaVersion").stringValue()))
			throw new IllegalArgumentException("unsupported source snapshot");
		var context = (tools.jackson.databind.node.ObjectNode) root.get("contextExtraction");
		if (context.has("qualityCounts")) throw new IllegalArgumentException("non-wire field");
		if (quality) {
			var counts = strictMapper.treeToValue(context.get("counts"), SourceContextSnapshot.QualityCounts.class);
			context.set("qualityCounts", context.get("counts"));
			context.set("counts", strictMapper.valueToTree(new com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts(
					counts.rawEntryCount(), counts.namedEntryCount() + counts.addressOnlyEntryCount(),
					counts.duplicateEntryCount(), counts.evidenceMismatchFieldCount())));
		}
		else {
			if (context.has("nonCandidateMentions")) throw new IllegalArgumentException("legacy mention field");
			context.putNull("qualityCounts"); context.putArray("nonCandidateMentions");
		}
		for (var place : root.get("placeContexts")) {
			var object = (tools.jackson.databind.node.ObjectNode) place;
			var identity = (tools.jackson.databind.node.ObjectNode) place.get("identityContext");
			if (object.has("identityKind") || object.has("entryLocator")) throw new IllegalArgumentException("non-wire place field");
			if (quality) {
				object.set("identityKind", identity.remove("identityKind"));
				object.set("entryLocator", identity.remove("entryLocator"));
			}
			else {
				if (identity.has("identityKind") || identity.has("entryLocator")) throw new IllegalArgumentException("legacy entry field");
				object.put("identityKind", "NAMED"); object.putNull("entryLocator");
			}
		}
		return strictMapper.treeToValue(root, SourceContextSnapshot.class);
	}

	public static byte[] framedBytes(List<String> orderedSlots) {
		if (orderedSlots == null || orderedSlots.isEmpty() || orderedSlots.getFirst() == null) {
			throw new IllegalArgumentException("a required context slot must be first");
		}
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		for (String slot : orderedSlots) {
			if (slot == null) {
				bytes.write(NULL_MARKER);
				continue;
			}
			byte[] value = slot.getBytes(StandardCharsets.UTF_8);
			bytes.write(PRESENT_MARKER);
			bytes.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array());
			bytes.writeBytes(value);
		}
		return bytes.toByteArray();
	}

	private static Map<String, Object> extraction(SourceContextSnapshot.Extraction extraction) {
		Map<String, Object> value = linked();
		value.put("modelId", extraction.modelId());
		value.put("profileVersion", extraction.profileVersion());
		value.put("policyVersion", extraction.policyVersion());
		value.put("promptSha256", extraction.promptSha256());
		value.put("schemaSha256", extraction.schemaSha256());
		value.put("mapperContractVersion", extraction.mapperContractVersion());
		return value;
	}

	private static Map<String, Object> contextExtraction(
			SourceContextSnapshot.ContextExtraction extraction) {
		Map<String, Object> value = linked();
		value.put("status", extraction.status().name());
		value.put("reasonCode", extraction.reasonCode());
		value.put("retryable", extraction.retryable());
		value.put("warningCodes", extraction.warningCodes());
		Map<String, Object> counts = linked();
		counts.put("rawPlaceItemCount", extraction.counts().rawPlaceItemCount());
		counts.put("namedPlaceCount", extraction.counts().namedPlaceCount());
		counts.put("duplicatePlaceCount", extraction.counts().duplicatePlaceCount());
		counts.put("evidenceMismatchFieldCount",
				extraction.counts().evidenceMismatchFieldCount());
		if (extraction.qualityCounts() == null) value.put("counts", counts);
		else {
			value.put("counts", extraction.qualityCounts());
			value.put("nonCandidateMentions", extraction.nonCandidateMentions().stream().map(mention -> {
				Map<String, Object> item = linked();
				item.put("kind", mention.kind().name());
				item.put("placeName", field(mention.placeName()));
				item.put("roleLocator", evidenceRef(mention.roleLocator()));
				item.put("scopeLocator", evidenceRef(mention.scopeLocator()));
				item.put("relatedPlaceContextId", mention.relatedPlaceContextId());
				return item;
			}).toList());
		}
		return value;
	}

	private static Map<String, Object> collection(SourceContextSnapshot.Collection collection) {
		Map<String, Object> value = linked();
		value.put("regionText", field(collection.regionText()));
		value.put("declaredPlaceCount", integerField(collection.declaredPlaceCount()));
		value.put("multiPlaceIntent", booleanField(collection.multiPlaceIntent()));
		return value;
	}

	private static Map<String, Object> sourcePresentation(
			SourceContextSnapshot.SourcePresentation presentation) {
		Map<String, Object> value = linked();
		value.put("status", presentation.status().name());
		Map<String, Object> title = linked();
		title.put("value", presentation.title().value());
		title.put("evidenceRefs", presentation.title().evidenceRefs().stream()
				.map(SourceContextCanonicalizer::evidenceRef).toList());
		value.put("title", title);
		value.put("tags", presentation.tags().stream().map(tag -> {
			Map<String, Object> item = linked();
			item.put("type", tag.type().name());
			item.put("text", tag.text());
			item.put("evidenceRef", evidenceRef(tag.evidenceRef()));
			return item;
		}).toList());
		return value;
	}

	private static Map<String, Object> sharedClaim(
			SourceContextSnapshot.SharedPlaceClaim claim) {
		Map<String, Object> value = linked();
		value.put("attributeType", claim.attributeType().name());
		value.put("text", claim.text());
		value.put("evidenceRef", evidenceRef(claim.evidenceRef()));
		return value;
	}

	private static Map<String, Object> place(SourceContextSnapshot.Place place) {
		Map<String, Object> value = linked();
		value.put("placeContextId", place.placeContextId());
		value.put("placeOrdinal", place.placeOrdinal());
		Map<String, Object> identity = identityContext(place.identityContext());
		if (place.entryLocator() != null) {
			identity.put("identityKind", place.identityKind().name());
			identity.put("entryLocator", evidenceRef(place.entryLocator()));
		}
		value.put("identityContext", identity);
		value.put("placeContext", placeContext(place.placeContext()));
		return value;
	}

	private static Map<String, Object> identityContext(
			SourceContextSnapshot.IdentityContext identity) {
		Map<String, Object> value = linked();
		value.put("placeName", field(identity.placeName()));
		value.put("branchHint", field(identity.branchHint()));
		value.put("regionHint", field(identity.regionHint()));
		value.put("addressHint", field(identity.addressHint()));
		value.put("contextHint", field(identity.contextHint()));
		return value;
	}

	private static Map<String, Object> placeContext(
			SourceContextSnapshot.PlaceContextDetails context) {
		Map<String, Object> value = linked();
		value.put("status", context.status().name());
		if (context.summary() == null) {
			value.put("summary", null);
		}
		else {
			Map<String, Object> summary = linked();
			summary.put("text", context.summary().text());
			summary.put("evidenceRefs", context.summary().evidenceRefs().stream()
					.map(SourceContextCanonicalizer::evidenceRef).toList());
			value.put("summary", summary);
		}
		value.put("keywords", context.keywords().stream().map(keyword -> {
			Map<String, Object> item = linked();
			item.put("text", keyword.text());
			item.put("evidenceRef", evidenceRef(keyword.evidenceRef()));
			return item;
		}).toList());
		value.put("mentionedItems", context.mentionedItems().stream().map(item -> {
			Map<String, Object> mapped = linked();
			mapped.put("type", item.type().name());
			mapped.put("text", item.text());
			mapped.put("evidenceRef", evidenceRef(item.evidenceRef()));
			return mapped;
		}).toList());
		value.put("businessHours", context.businessHours().stream().map(hour -> {
			Map<String, Object> item = linked();
			item.put("text", hour.text());
			item.put("evidenceRef", evidenceRef(hour.evidenceRef()));
			return item;
		}).toList());
		return value;
	}

	private static Map<String, Object> field(SourceContextField field) {
		Map<String, Object> value = linked();
		value.put("value", field.value());
		value.put("evidenceRef", field.evidenceRef() == null
				? null : evidenceRef(field.evidenceRef()));
		value.put("warningCodes", field.warningCodes());
		return value;
	}

	private static Map<String, Object> integerField(
			SourceContextSnapshot.IntegerField field) {
		Map<String, Object> value = linked();
		value.put("value", field.value());
		value.put("evidenceRef", field.evidenceRef() == null
				? null : evidenceRef(field.evidenceRef()));
		value.put("warningCodes", field.warningCodes());
		return value;
	}

	private static Map<String, Object> booleanField(
			SourceContextSnapshot.BooleanField field) {
		Map<String, Object> value = linked();
		value.put("value", field.value());
		value.put("evidenceRef", field.evidenceRef() == null
				? null : evidenceRef(field.evidenceRef()));
		value.put("warningCodes", field.warningCodes());
		return value;
	}

	private static Map<String, Object> evidenceRef(CaptionEvidenceRef evidence) {
		Map<String, Object> value = linked();
		value.put("channel", evidence.channel().name());
		value.put("startCodePoint", evidence.startCodePoint());
		value.put("endCodePoint", evidence.endCodePoint());
		return value;
	}

	private static Map<String, Object> linked() {
		return new LinkedHashMap<>();
	}

	private static byte[] sha256(List<String> slots) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(framedBytes(slots));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}
}
