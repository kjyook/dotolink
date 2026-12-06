package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import org.junit.jupiter.api.Test;

class SourceContextSnapshotValidatorV2Test {

	private static final String CAPTION = "성수 카페 2곳\nA카페\n포토존이 있어요\nB카페\n포토존이 있어요";

	private final SourceContextSnapshotValidatorV2 validator =
			new SourceContextSnapshotValidatorV2();

	@Test
	void repeatedTextIsAcceptedOnlyAtItsStoredPlaceLocalLocator() {
		SourceContextSnapshot valid = snapshot(firstRef("포토존"), null);
		SourceContextSnapshot crossPlace = snapshot(secondRef("포토존"), null);

		assertThatCode(() -> this.validator.validate(CAPTION, valid)).doesNotThrowAnyException();
		assertThatThrownBy(() -> this.validator.validate(CAPTION, crossPlace))
				.isInstanceOf(SourceContextSnapshotValidatorV2.InvalidSnapshotException.class);
	}

	@Test
	void storedSummaryStyleIsRevalidatedBeforeAHitCanBeProjected() {
		SourceContextSnapshot invalidStyle = snapshot(
				firstRef("포토존"), "포토존이 있음");

		assertThatThrownBy(() -> this.validator.validate(CAPTION, invalidStyle))
				.isInstanceOf(SourceContextSnapshotValidatorV2.InvalidSnapshotException.class);
	}

	@Test
	void mapperRejectedGenericAndUnsupportedValuesCannotReenterThroughCache() {
		SourceContextSnapshot base = snapshot(firstRef("포토존"), null);
		SourceContextSnapshot genericTitle = copy(
				base,
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.AVAILABLE,
						new SourceContextSnapshot.Title("모음집", List.of(firstRef("성수 카페 2곳"))),
						List.of()),
				List.of(), base.placeContexts());
		SourceContextSnapshot structuralClaim = copy(
				base, base.sourcePresentation(),
				List.of(new SourceContextSnapshot.SharedPlaceClaim(
						SourceContextSnapshot.SharedAttributeType.ATMOSPHERE,
						"성수", firstRef("성수"))), base.placeContexts());
		SourceContextSnapshot unsupportedSummary = snapshot(
				firstRef("포토존"), "유명한 포토존을 운영해요.");

		assertThatThrownBy(() -> this.validator.validate(CAPTION, genericTitle))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> this.validator.validate(CAPTION, structuralClaim))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> this.validator.validate(CAPTION, unsupportedSummary))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static SourceContextSnapshot snapshot(
			CaptionEvidenceRef keywordRef, String summaryText) {
		SourceContextSnapshot.Extraction extraction = new SourceContextSnapshot.Extraction(
				"gemini-3.5-flash-lite", "gemini-place-collection-context-v2",
				"caption-source-presentation-and-place-context-v2", "1".repeat(64),
				"2".repeat(64), "place-context-mapper-v2");
		SourceContextSnapshot.ContextExtraction context =
				new SourceContextSnapshot.ContextExtraction(
						ContextExtractionStatus.SUCCEEDED, null, false, List.of(),
						new ContextExtractionCounts(2, 2, 0, 0));
		CaptionEvidenceRef countRef = firstRef("2곳");
		SourceContextSnapshot.Collection collection = new SourceContextSnapshot.Collection(
				field("성수", firstRef("성수")),
				new SourceContextSnapshot.IntegerField(2, countRef, List.of()),
				new SourceContextSnapshot.BooleanField(true, countRef, List.of()));
		SourceContextSnapshot.SourcePresentation presentation =
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.NOT_STATED,
						new SourceContextSnapshot.Title(null, List.of()), List.of());
		SourceContextSnapshot.Summary summary = summaryText == null ? null
				: new SourceContextSnapshot.Summary(summaryText, List.of(firstRef("포토존이 있어요")));
		SourceContextSnapshot.PlaceContextDetails firstDetails =
				new SourceContextSnapshot.PlaceContextDetails(
						SourceContextSnapshot.PlaceContextStatus.AVAILABLE, summary,
						List.of(new SourceContextSnapshot.Keyword("포토존", keywordRef)),
						List.of(), List.of());
		SourceContextSnapshot.PlaceContextDetails secondDetails =
				new SourceContextSnapshot.PlaceContextDetails(
						SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE,
						null, List.of(), List.of(), List.of());
		return new SourceContextSnapshot(
				SourceContextSnapshot.SCHEMA_VERSION, extraction, context, collection,
				presentation, List.of(), List.of(
						new SourceContextSnapshot.Place("pc-1", 1,
								identity("A카페"), firstDetails),
						new SourceContextSnapshot.Place("pc-2", 2,
								identity("B카페"), secondDetails)));
	}

	private static SourceContextSnapshot copy(
			SourceContextSnapshot source,
			SourceContextSnapshot.SourcePresentation presentation,
			List<SourceContextSnapshot.SharedPlaceClaim> claims,
			List<SourceContextSnapshot.Place> places) {
		return new SourceContextSnapshot(
				source.schemaVersion(), source.extraction(), source.contextExtraction(),
				source.collectionContext(), presentation, claims, places);
	}

	private static SourceContextSnapshot.IdentityContext identity(String name) {
		return new SourceContextSnapshot.IdentityContext(
				field(name, firstRef(name)), SourceContextField.absent(),
				SourceContextField.absent(), SourceContextField.absent(),
				SourceContextField.absent());
	}

	private static SourceContextField field(String value, CaptionEvidenceRef ref) {
		return new SourceContextField(value, ref, List.of());
	}

	private static CaptionEvidenceRef firstRef(String value) {
		return ref(value, 0);
	}

	private static CaptionEvidenceRef secondRef(String value) {
		return ref(value, 1);
	}

	private static CaptionEvidenceRef ref(String value, int occurrence) {
		int utf16 = -1;
		int from = 0;
		for (int index = 0; index <= occurrence; index++) {
			utf16 = CAPTION.indexOf(value, from);
			from = utf16 + value.length();
		}
		int start = CAPTION.codePointCount(0, utf16);
		return new CaptionEvidenceRef(
				EvidenceChannel.CAPTION, start, start + value.codePointCount(0, value.length()));
	}
}
