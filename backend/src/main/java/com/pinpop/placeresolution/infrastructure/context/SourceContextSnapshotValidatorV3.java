package com.pinpop.placeresolution.infrastructure.context;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.domain.context.SourceCaptionOwnershipV2;

/** Maps adapter snapshot values to the shared Caption ownership policy. */
public final class SourceContextSnapshotValidatorV3 {

	private final SourceCaptionOwnershipV2 ownership = new SourceCaptionOwnershipV2();

	public void validate(String caption, SourceContextSnapshot snapshot) {
		if (caption == null || caption.isEmpty() || snapshot == null) {
			throw new InvalidSnapshotException();
		}
		try {
			boolean currentPolicy = SourceContextProtocolV3.usesQuoteBoundaries(snapshot.extraction().policyVersion());
			var mentions = snapshot.contextExtraction().nonCandidateMentions();
			if (currentPolicy) {
				for (var mention : mentions) {
					if (mention.kind() == SourceContextSnapshot.MentionKind.INCIDENTAL_FUTURE_PLACE) {
						SourceEntryRoles.validateIncidentalNameScope(caption, mention);
					}
				}
			}
			this.ownership.validate(caption, context(snapshot), currentPolicy,
					currentPolicy ? SourceEntryRoles.incidentalNameScopes(mentions) : java.util.Map.of());
			for (var place : snapshot.placeContexts()) {
				var locator = place.entryLocator();
				if (locator == null || locator.endCodePoint() > caption.codePointCount(0, caption.length()))
					throw new IllegalArgumentException();
				for (var mention : snapshot.contextExtraction().nonCandidateMentions()) {
					if (mention.kind() == SourceContextSnapshot.MentionKind.INCIDENTAL_FUTURE_PLACE) {
						var scope = mention.scopeLocator();
						var refs = new java.util.ArrayList<CaptionEvidenceRef>();
						if (place.placeContext().summary() != null) refs.addAll(place.placeContext().summary().evidenceRefs());
						place.placeContext().keywords().forEach(item -> refs.add(item.evidenceRef()));
						place.placeContext().mentionedItems().forEach(item -> refs.add(item.evidenceRef()));
						if (refs.stream().anyMatch(ref -> ref.startCodePoint() < scope.endCodePoint() && ref.endCodePoint() > scope.startCodePoint()))
							throw new IllegalArgumentException();
					}
				}
			}
		}
		catch (IllegalArgumentException | IndexOutOfBoundsException exception) {
			throw new InvalidSnapshotException();
		}
	}

	private static SourceCaptionOwnershipV2.CaptionContext context(SourceContextSnapshot value) {
		var collection = value.collectionContext();
		var presentation = value.sourcePresentation();
		return new SourceCaptionOwnershipV2.CaptionContext(
				new SourceCaptionOwnershipV2.Collection(field(collection.regionText()),
						new SourceCaptionOwnershipV2.Count(collection.declaredPlaceCount().value(),
								range(collection.declaredPlaceCount().evidenceRef())),
						range(collection.multiPlaceIntent().evidenceRef())),
				new SourceCaptionOwnershipV2.Presentation(
						new SourceCaptionOwnershipV2.Title(presentation.title().value(),
								presentation.title().evidenceRefs().stream()
										.map(SourceContextSnapshotValidatorV3::range).toList()),
						presentation.tags().stream().map(tag ->
								new SourceCaptionOwnershipV2.TypedText(tag.type().name(), tag.text(),
										range(tag.evidenceRef()))).toList()),
				value.sharedPlaceClaims().stream().map(claim ->
						new SourceCaptionOwnershipV2.TypedText(claim.attributeType().name(),
								claim.text(), range(claim.evidenceRef()))).toList(),
				value.placeContexts().stream().map(SourceContextSnapshotValidatorV3::place).toList(),
				value.contextExtraction().qualityCounts().rawEntryCount() - value.contextExtraction().qualityCounts().excludedEntryCount(),
				value.contextExtraction().qualityCounts().namedEntryCount() + value.contextExtraction().qualityCounts().addressOnlyEntryCount(),
				value.contextExtraction().qualityCounts().duplicateEntryCount());
	}

	private static SourceCaptionOwnershipV2.Place place(SourceContextSnapshot.Place value) {
		var identity = value.identityContext();
		var details = value.placeContext();
		return new SourceCaptionOwnershipV2.Place(
				new SourceCaptionOwnershipV2.Identity(field(identity.placeName()),
						field(identity.branchHint()), field(identity.regionHint()),
						field(identity.addressHint()), field(identity.contextHint())),
				new SourceCaptionOwnershipV2.Details(details.summary() == null ? null
						: new SourceCaptionOwnershipV2.Summary(details.summary().text(),
								details.summary().evidenceRefs().stream()
										.map(SourceContextSnapshotValidatorV3::range).toList()),
						details.keywords().stream().map(keyword ->
								new SourceCaptionOwnershipV2.TextEvidence(keyword.text(),
										range(keyword.evidenceRef()))).toList(),
						details.mentionedItems().stream().map(item ->
								new SourceCaptionOwnershipV2.TypedText(item.type().name(), item.text(),
										range(item.evidenceRef()))).toList(),
						details.businessHours().stream().map(hour ->
								new SourceCaptionOwnershipV2.TextEvidence(hour.text(),
										range(hour.evidenceRef()))).toList()));
	}

	private static SourceCaptionOwnershipV2.Field field(SourceContextField value) {
		return new SourceCaptionOwnershipV2.Field(value.value(), range(value.evidenceRef()));
	}

	private static SourceCaptionOwnershipV2.Range range(CaptionEvidenceRef value) {
		return value == null ? null : new SourceCaptionOwnershipV2.Range(
				value.startCodePoint(), value.endCodePoint());
	}

	/** Only final snapshot policy rejection is converted to model INVALID_OUTPUT. */
	public static final class InvalidSnapshotException extends IllegalArgumentException {
		private InvalidSnapshotException() {
			super("source context snapshot does not satisfy Caption ownership");
		}
	}
}
