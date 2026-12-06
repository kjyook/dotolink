package com.pinpop.placeresolution.infrastructure.context;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.domain.context.SourceCaptionOwnershipV1;

/** Maps adapter snapshot values to the shared Caption ownership policy. */
public final class SourceContextSnapshotValidatorV2 {

	private final SourceCaptionOwnershipV1 ownership = new SourceCaptionOwnershipV1();

	public void validate(String caption, SourceContextSnapshot snapshot) {
		if (caption == null || caption.isEmpty() || snapshot == null) {
			throw new InvalidSnapshotException();
		}
		try {
			this.ownership.validate(caption, context(snapshot));
		}
		catch (IllegalArgumentException exception) {
			throw new InvalidSnapshotException();
		}
	}

	private static SourceCaptionOwnershipV1.CaptionContext context(SourceContextSnapshot value) {
		var collection = value.collectionContext();
		var presentation = value.sourcePresentation();
		return new SourceCaptionOwnershipV1.CaptionContext(
				new SourceCaptionOwnershipV1.Collection(field(collection.regionText()),
						new SourceCaptionOwnershipV1.Count(collection.declaredPlaceCount().value(),
								range(collection.declaredPlaceCount().evidenceRef())),
						range(collection.multiPlaceIntent().evidenceRef())),
				new SourceCaptionOwnershipV1.Presentation(
						new SourceCaptionOwnershipV1.Title(presentation.title().value(),
								presentation.title().evidenceRefs().stream()
										.map(SourceContextSnapshotValidatorV2::range).toList()),
						presentation.tags().stream().map(tag ->
								new SourceCaptionOwnershipV1.TypedText(tag.type().name(), tag.text(),
										range(tag.evidenceRef()))).toList()),
				value.sharedPlaceClaims().stream().map(claim ->
						new SourceCaptionOwnershipV1.TypedText(claim.attributeType().name(),
								claim.text(), range(claim.evidenceRef()))).toList(),
				value.placeContexts().stream().map(SourceContextSnapshotValidatorV2::place).toList(),
				value.contextExtraction().counts().rawPlaceItemCount(),
				value.contextExtraction().counts().namedPlaceCount(),
				value.contextExtraction().counts().duplicatePlaceCount());
	}

	private static SourceCaptionOwnershipV1.Place place(SourceContextSnapshot.Place value) {
		var identity = value.identityContext();
		var details = value.placeContext();
		return new SourceCaptionOwnershipV1.Place(
				new SourceCaptionOwnershipV1.Identity(field(identity.placeName()),
						field(identity.branchHint()), field(identity.regionHint()),
						field(identity.addressHint()), field(identity.contextHint())),
				new SourceCaptionOwnershipV1.Details(details.summary() == null ? null
						: new SourceCaptionOwnershipV1.Summary(details.summary().text(),
								details.summary().evidenceRefs().stream()
										.map(SourceContextSnapshotValidatorV2::range).toList()),
						details.keywords().stream().map(keyword ->
								new SourceCaptionOwnershipV1.TextEvidence(keyword.text(),
										range(keyword.evidenceRef()))).toList(),
						details.mentionedItems().stream().map(item ->
								new SourceCaptionOwnershipV1.TypedText(item.type().name(), item.text(),
										range(item.evidenceRef()))).toList(),
						details.businessHours().stream().map(hour ->
								new SourceCaptionOwnershipV1.TextEvidence(hour.text(),
										range(hour.evidenceRef()))).toList()));
	}

	private static SourceCaptionOwnershipV1.Field field(SourceContextField value) {
		return new SourceCaptionOwnershipV1.Field(value.value(), range(value.evidenceRef()));
	}

	private static SourceCaptionOwnershipV1.Range range(CaptionEvidenceRef value) {
		return value == null ? null : new SourceCaptionOwnershipV1.Range(
				value.startCodePoint(), value.endCodePoint());
	}

	/** Only final snapshot policy rejection is converted to model INVALID_OUTPUT. */
	public static final class InvalidSnapshotException extends IllegalArgumentException {
		private InvalidSnapshotException() {
			super("source context snapshot does not satisfy Caption ownership");
		}
	}
}
