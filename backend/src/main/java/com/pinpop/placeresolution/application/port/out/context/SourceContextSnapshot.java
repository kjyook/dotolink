package com.pinpop.placeresolution.application.port.out.context;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Quote-free, versioned output of the Gemini source-context v2 mapper.
 *
 * <p>This value is the dormant seam consumed by the later proof/cache work. It contains no URL,
 * owner, Caption quote, prompt body or provider response.
 */
public record SourceContextSnapshot(
		String schemaVersion,
		Extraction extraction,
		ContextExtraction contextExtraction,
		Collection collectionContext,
		SourcePresentation sourcePresentation,
		List<SharedPlaceClaim> sharedPlaceClaims,
		List<Place> placeContexts) {

	public static final String SCHEMA_VERSION = "source-context-snapshot.v1";

	public static final String QUALITY_SCHEMA_VERSION = "source-context-snapshot.v2";

	public SourceContextSnapshot {
		if (!SCHEMA_VERSION.equals(schemaVersion) && !QUALITY_SCHEMA_VERSION.equals(schemaVersion)) {
			throw new IllegalArgumentException("unexpected source context schemaVersion");
		}
		Objects.requireNonNull(extraction, "extraction");
		Objects.requireNonNull(contextExtraction, "contextExtraction");
		Objects.requireNonNull(collectionContext, "collectionContext");
		Objects.requireNonNull(sourcePresentation, "sourcePresentation");
		sharedPlaceClaims = List.copyOf(Objects.requireNonNull(
				sharedPlaceClaims, "sharedPlaceClaims"));
		placeContexts = List.copyOf(Objects.requireNonNull(placeContexts, "placeContexts"));
		if (sharedPlaceClaims.size() > 3) {
			throw new IllegalArgumentException("sharedPlaceClaims must contain at most 3 items");
		}
		if (placeContexts.size() > ContextContract.MAX_PLACE_CONTEXTS) {
			throw new IllegalArgumentException("placeContexts must contain at most 10 items");
		}
		boolean quality = QUALITY_SCHEMA_VERSION.equals(schemaVersion);
		if (quality != (contextExtraction.qualityCounts() != null))
			throw new IllegalArgumentException("snapshot version and counts disagree");
		if (!quality && !contextExtraction.nonCandidateMentions().isEmpty())
			throw new IllegalArgumentException("legacy snapshot cannot carry non-candidate mentions");
		if (quality && contextExtraction.qualityCounts().retained() != placeContexts.size())
			throw new IllegalArgumentException("source entry counts disagree");
		for (Place place : placeContexts) {
			if (quality != (place.entryLocator() != null)) throw new IllegalArgumentException("entry locator version mismatch");
			if (!quality && !place.identityContext().placeName().isPresent()) throw new IllegalArgumentException("legacy place requires name");
			if ((place.identityKind() == IdentityKind.NAMED) != place.identityContext().placeName().isPresent())
				throw new IllegalArgumentException("identity kind mismatch");
		}

		for (int index = 0; index < placeContexts.size(); index++) {
			Place place = placeContexts.get(index);
			int expectedOrdinal = index + 1;
			if (place.placeOrdinal() != expectedOrdinal
					|| !("pc-" + expectedOrdinal).equals(place.placeContextId())) {
				throw new IllegalArgumentException(
						"place contexts must use numeric pc-N source order");
			}
		}
	}

	public record Extraction(
			String modelId,
			String profileVersion,
			String policyVersion,
			String promptSha256,
			String schemaSha256,
			String mapperContractVersion) {

		public Extraction {
			requireMetadata(modelId, "modelId");
			requireMetadata(profileVersion, "profileVersion");
			requireMetadata(policyVersion, "policyVersion");
			requireHash(promptSha256, "promptSha256");
			requireHash(schemaSha256, "schemaSha256");
			requireMetadata(mapperContractVersion, "mapperContractVersion");
		}

		@Override
		public String toString() {
			return "Extraction[metadata=<redacted>, hashes=<redacted>]";
		}
	}

	public record ContextExtraction(
			ContextExtractionStatus status,
			String reasonCode,
			boolean retryable,
			List<String> warningCodes,
			ContextExtractionCounts counts,
			QualityCounts qualityCounts,
			List<NonCandidateMention> nonCandidateMentions) {

		public ContextExtraction(ContextExtractionStatus status, String reasonCode, boolean retryable,
				List<String> warningCodes, ContextExtractionCounts counts) {
			this(status, reasonCode, retryable, warningCodes, counts, null, List.of());
		}

		public ContextExtraction {
			nonCandidateMentions = List.copyOf(Objects.requireNonNull(nonCandidateMentions));
			if (nonCandidateMentions.size() > 10) throw new IllegalArgumentException("too many non-candidate mentions");
			Objects.requireNonNull(status, "status");
			warningCodes = List.copyOf(Objects.requireNonNull(warningCodes, "warningCodes"));
			Objects.requireNonNull(counts, "counts");
			ContextExtractionOutcome checked =
					new ContextExtractionOutcome(status, reasonCode, retryable, warningCodes);
			if (!checked.carriesContext()) {
				throw new IllegalArgumentException(
						"snapshot contextExtraction must carry validated context");
			}
			if (counts.evidenceMismatchFieldCount() > 270) {
				throw new IllegalArgumentException(
						"evidenceMismatchFieldCount must not exceed 270");
			}
		}

		public static ContextExtraction from(
				ContextExtractionOutcome outcome, ContextExtractionCounts counts) {
			return new ContextExtraction(
					outcome.status(), outcome.reasonCode(), outcome.retryable(),
					outcome.warningCodes(), counts);
		}
	}

	public record Collection(
			SourceContextField regionText,
			IntegerField declaredPlaceCount,
			BooleanField multiPlaceIntent) {

		public Collection {
			Objects.requireNonNull(regionText, "regionText");
			Objects.requireNonNull(declaredPlaceCount, "declaredPlaceCount");
			Objects.requireNonNull(multiPlaceIntent, "multiPlaceIntent");
			if ((declaredPlaceCount.value() == null) != (multiPlaceIntent.value() == null)) {
				throw new IllegalArgumentException(
						"declared count and multi-place intent must share nullability");
			}
			if (declaredPlaceCount.value() != null) {
				if (!declaredPlaceCount.evidenceRef().equals(multiPlaceIntent.evidenceRef())
						|| multiPlaceIntent.value() != (declaredPlaceCount.value() >= 2)) {
					throw new IllegalArgumentException(
							"multi-place intent must derive from declared count");
				}
			}
		}
	}

	public record IntegerField(
			Integer value,
			CaptionEvidenceRef evidenceRef,
			List<String> warningCodes) {

		public IntegerField {
			warningCodes = ContextContract.requireWarningCodes(
					warningCodes, "integer field warningCodes",
					java.util.Set.of(ContextContract.WARNING_EVIDENCE_MISMATCH));
			if ((value == null) != (evidenceRef == null)) {
				throw new IllegalArgumentException(
						"integer value and evidenceRef must share nullability");
			}
			if (value != null && (value < 1 || value > 999 || !warningCodes.isEmpty())) {
				throw new IllegalArgumentException("present integer field is invalid");
			}
		}
	}

	public record BooleanField(
			Boolean value,
			CaptionEvidenceRef evidenceRef,
			List<String> warningCodes) {

		public BooleanField {
			warningCodes = ContextContract.requireWarningCodes(
					warningCodes, "boolean field warningCodes", java.util.Set.of());
			if ((value == null) != (evidenceRef == null)) {
				throw new IllegalArgumentException(
						"boolean value and evidenceRef must share nullability");
			}
		}
	}

	public enum SourcePresentationStatus {
		AVAILABLE,
		NOT_STATED
	}

	public record SourcePresentation(
			SourcePresentationStatus status,
			Title title,
			List<Tag> tags) {

		public SourcePresentation {
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(title, "title");
			tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
			if (tags.size() > 4) {
				throw new IllegalArgumentException("source tags must contain at most 4 items");
			}
			boolean available = title.value() != null || !tags.isEmpty();
			if (available != (status == SourcePresentationStatus.AVAILABLE)) {
				throw new IllegalArgumentException(
						"source presentation status must derive from title and tags");
			}
		}

		@Override
		public String toString() {
			return "SourcePresentation[status=" + this.status
					+ ", title=<redacted>, tagCount=" + this.tags.size() + "]";
		}
	}

	public record Title(String value, List<CaptionEvidenceRef> evidenceRefs) {

		public Title {
			evidenceRefs = List.copyOf(Objects.requireNonNull(evidenceRefs, "evidenceRefs"));
			if ((value == null) != evidenceRefs.isEmpty()) {
				throw new IllegalArgumentException(
						"title value and evidenceRefs must be absent or present together");
			}
			if (value != null) {
				requireBytes(value, 1, 240, "title value");
				if (evidenceRefs.size() > 3) {
					throw new IllegalArgumentException("title must have at most 3 evidence refs");
				}
			}
		}

		@Override
		public String toString() {
			return "Title[value=" + (this.value == null ? "null" : "<redacted>")
					+ ", evidenceRefCount=" + this.evidenceRefs.size() + "]";
		}
	}

	public enum TagType {
		CATEGORY,
		REGION,
		THEME,
		USE_CASE
	}

	public record Tag(TagType type, String text, CaptionEvidenceRef evidenceRef) {

		public Tag {
			Objects.requireNonNull(type, "type");
			requireBytes(text, 1, 64, "tag text");
			Objects.requireNonNull(evidenceRef, "evidenceRef");
		}

		@Override
		public String toString() {
			return "Tag[type=" + this.type + ", text=<redacted>, evidenceRef="
					+ this.evidenceRef + "]";
		}
	}

	public enum SharedAttributeType {
		MENU_ITEM_QUALITY,
		USE_CASE,
		ATMOSPHERE,
		AMENITY
	}

	public record SharedPlaceClaim(
			SharedAttributeType attributeType,
			String text,
			CaptionEvidenceRef evidenceRef) {

		public SharedPlaceClaim {
			Objects.requireNonNull(attributeType, "attributeType");
			requireBytes(text, 1, 256, "shared claim text");
			Objects.requireNonNull(evidenceRef, "evidenceRef");
		}

		@Override
		public String toString() {
			return "SharedPlaceClaim[attributeType=" + this.attributeType
					+ ", text=<redacted>, evidenceRef=" + this.evidenceRef + "]";
		}
	}

	public enum IdentityKind { NAMED, ADDRESS_ONLY }
	public enum MentionKind { FORMER_NAME, INCIDENTAL_FUTURE_PLACE }

	public record QualityCounts(int rawEntryCount, int namedEntryCount, int addressOnlyEntryCount,
			int excludedEntryCount, int duplicateEntryCount, int evidenceMismatchFieldCount) {
		public QualityCounts {
			if (rawEntryCount < 0 || rawEntryCount > 10 || namedEntryCount < 0 || addressOnlyEntryCount < 0
					|| excludedEntryCount < 0 || duplicateEntryCount < 0 || evidenceMismatchFieldCount < 0
					|| namedEntryCount + addressOnlyEntryCount + excludedEntryCount > rawEntryCount
					|| duplicateEntryCount > namedEntryCount + addressOnlyEntryCount)
				throw new IllegalArgumentException("invalid source entry counts");
		}
		public int retained() { return namedEntryCount + addressOnlyEntryCount - duplicateEntryCount; }
		public int dropped() { return rawEntryCount - namedEntryCount - addressOnlyEntryCount - excludedEntryCount; }
	}

	public record NonCandidateMention(MentionKind kind, SourceContextField placeName,
			CaptionEvidenceRef roleLocator, CaptionEvidenceRef scopeLocator, String relatedPlaceContextId) {
		public NonCandidateMention {
			Objects.requireNonNull(kind); Objects.requireNonNull(placeName);
			Objects.requireNonNull(roleLocator); Objects.requireNonNull(scopeLocator);
			if (!placeName.isPresent() || placeName.value().getBytes(StandardCharsets.UTF_8).length > 512
					|| placeName.evidenceRef().startCodePoint() < scopeLocator.startCodePoint()
					|| placeName.evidenceRef().endCodePoint() > scopeLocator.endCodePoint()
					|| roleLocator.startCodePoint() < scopeLocator.startCodePoint()
					|| roleLocator.endCodePoint() > scopeLocator.endCodePoint()
					|| (relatedPlaceContextId != null && !relatedPlaceContextId.matches("pc-(?:[1-9]|10)"))
					|| (kind == MentionKind.FORMER_NAME && relatedPlaceContextId == null))
				throw new IllegalArgumentException("invalid non-candidate mention");
		}
	}

	public record Place(
			String placeContextId,
			int placeOrdinal,
			IdentityContext identityContext,
			PlaceContextDetails placeContext,
			IdentityKind identityKind,
			CaptionEvidenceRef entryLocator) {

		public Place(String placeContextId, int placeOrdinal, IdentityContext identityContext, PlaceContextDetails placeContext) {
			this(placeContextId, placeOrdinal, identityContext, placeContext, IdentityKind.NAMED, null);
		}

		public Place {
			if (placeOrdinal < 1 || placeOrdinal > 10
					|| !("pc-" + placeOrdinal).equals(placeContextId)) {
				throw new IllegalArgumentException("place identity must be pc-1..pc-10");
			}
			Objects.requireNonNull(identityContext, "identityContext");
			Objects.requireNonNull(placeContext, "placeContext");
		}

		@Override
		public String toString() {
			return "Place[placeContextId=" + this.placeContextId
					+ ", placeOrdinal=" + this.placeOrdinal
					+ ", identityContext=<redacted>, placeContext=<redacted>]";
		}
	}

	public record IdentityContext(
			SourceContextField placeName,
			SourceContextField branchHint,
			SourceContextField regionHint,
			SourceContextField addressHint,
			SourceContextField contextHint) {

		public IdentityContext {
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(branchHint, "branchHint");
			Objects.requireNonNull(regionHint, "regionHint");
			Objects.requireNonNull(addressHint, "addressHint");
			Objects.requireNonNull(contextHint, "contextHint");
			if ((!placeName.isPresent() && !addressHint.isPresent()) || !placeName.warningCodes().isEmpty()) {
				throw new IllegalArgumentException(
						"identity context requires an evidence-backed place name");
			}
		}

		@Override
		public String toString() {
			return "IdentityContext[fields=<redacted>]";
		}
	}

	public enum PlaceContextStatus {
		AVAILABLE,
		NOT_STATED_FOR_PLACE,
		AMBIGUOUS_ATTRIBUTION
	}

	public record PlaceContextDetails(
			PlaceContextStatus status,
			Summary summary,
			List<Keyword> keywords,
			List<MentionedItem> mentionedItems,
			List<BusinessHour> businessHours) {

		public PlaceContextDetails {
			Objects.requireNonNull(status, "status");
			keywords = List.copyOf(Objects.requireNonNull(keywords, "keywords"));
			mentionedItems = List.copyOf(Objects.requireNonNull(mentionedItems, "mentionedItems"));
			businessHours = List.copyOf(Objects.requireNonNull(businessHours, "businessHours"));
			if (keywords.size() > 5 || mentionedItems.size() > 8 || businessHours.size() > 4) {
				throw new IllegalArgumentException("place context array exceeds its limit");
			}
			boolean descriptive = summary != null || !keywords.isEmpty() || !mentionedItems.isEmpty();
			if (descriptive != (status == PlaceContextStatus.AVAILABLE)) {
				throw new IllegalArgumentException(
						"place context status must derive from descriptive values");
			}
		}

		@Override
		public String toString() {
			return "PlaceContextDetails[status=" + this.status
					+ ", summary=" + (this.summary == null ? "null" : "<redacted>")
					+ ", keywordCount=" + this.keywords.size()
					+ ", mentionedItemCount=" + this.mentionedItems.size()
					+ ", businessHourCount=" + this.businessHours.size() + "]";
		}
	}

	public record Summary(String text, List<CaptionEvidenceRef> evidenceRefs) {

		public Summary {
			requireBytes(text, 1, 600, "summary text");
			evidenceRefs = List.copyOf(Objects.requireNonNull(evidenceRefs, "evidenceRefs"));
			if (evidenceRefs.isEmpty() || evidenceRefs.size() > 3) {
				throw new IllegalArgumentException("summary requires 1..3 evidence refs");
			}
		}

		@Override
		public String toString() {
			return "Summary[text=<redacted>, evidenceRefCount="
					+ this.evidenceRefs.size() + "]";
		}
	}

	public record Keyword(String text, CaptionEvidenceRef evidenceRef) {

		public Keyword {
			requireBytes(text, 1, 64, "keyword text");
			Objects.requireNonNull(evidenceRef, "evidenceRef");
		}

		@Override
		public String toString() {
			return "Keyword[text=<redacted>, evidenceRef=" + this.evidenceRef + "]";
		}
	}

	public enum MentionedItemType {
		MENU_ITEM,
		PRODUCT,
		SERVICE,
		AMENITY,
		OTHER
	}

	public record MentionedItem(
			MentionedItemType type,
			String text,
			CaptionEvidenceRef evidenceRef) {

		public MentionedItem {
			Objects.requireNonNull(type, "type");
			requireBytes(text, 1, 128, "mentioned item text");
			Objects.requireNonNull(evidenceRef, "evidenceRef");
		}

		@Override
		public String toString() {
			return "MentionedItem[type=" + this.type
					+ ", text=<redacted>, evidenceRef=" + this.evidenceRef + "]";
		}
	}

	public record BusinessHour(String text, CaptionEvidenceRef evidenceRef) {

		public BusinessHour {
			requireBytes(text, 1, 256, "business hour text");
			Objects.requireNonNull(evidenceRef, "evidenceRef");
		}

		@Override
		public String toString() {
			return "BusinessHour[text=<redacted>, evidenceRef=" + this.evidenceRef + "]";
		}
	}

	private static void requireMetadata(String value, String field) {
		requireBytes(value, 1, 128, field);
	}

	private static void requireHash(String value, String field) {
		if (value == null || value.length() != 64) {
			throw new IllegalArgumentException(field + " must be lowercase 64-hex");
		}
		try {
			byte[] bytes = HexFormat.of().parseHex(value);
			if (bytes.length != 32 || !HexFormat.of().formatHex(bytes).equals(value)) {
				throw new IllegalArgumentException(field + " must be lowercase 64-hex");
			}
		}
		catch (IllegalArgumentException exception) {
			throw new IllegalArgumentException(field + " must be lowercase 64-hex", exception);
		}
	}

	private static void requireBytes(String value, int minimum, int maximum, String field) {
		ContextContract.requireWellFormedUnicode(value, field);
		if (value.indexOf('\u0000') >= 0) {
			throw new IllegalArgumentException(field + " must not contain U+0000");
		}
		int bytes = value.getBytes(StandardCharsets.UTF_8).length;
		if (bytes < minimum || bytes > maximum) {
			throw new IllegalArgumentException(
					field + " must contain " + minimum + ".." + maximum + " UTF-8 bytes");
		}
	}

	@Override
	public String toString() {
		return "SourceContextSnapshot[schemaVersion=" + this.schemaVersion
				+ ", extraction=<redacted>"
				+ ", contextExtraction=" + this.contextExtraction
				+ ", collectionContext=<redacted>, sourcePresentation=<redacted>"
				+ ", sharedPlaceClaims=" + (this.sharedPlaceClaims.isEmpty() ? "<empty>" : "<redacted>")
				+ ", placeContexts=" + (this.placeContexts.isEmpty() ? "<empty>" : "<redacted>")
				+ "]";
	}
}
