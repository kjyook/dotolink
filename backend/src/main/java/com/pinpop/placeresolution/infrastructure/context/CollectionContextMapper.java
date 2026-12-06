package com.pinpop.placeresolution.infrastructure.context;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.pinpop.placeresolution.application.port.out.context.CollectionContext;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.ContextContract;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionOutcome;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes;
import com.pinpop.placeresolution.application.port.out.context.EvidenceOffsets;
import com.pinpop.placeresolution.application.port.out.context.PlaceContext;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns collection-context model output into validated caption evidence.
 *
 * <p>The order of the steps is the contract, not an implementation choice. Place names are
 * validated first, the surviving places are reordered by where their names appear in the caption,
 * each one's local span is computed once on that order, hints are then checked against their own
 * span, duplicates are dropped and identifiers are assigned last. Fixing the order is what makes
 * the same model output produce the same spans and the same public identifiers every time.
 *
 * <p>Reordering matters on its own. For a caption reading {@code A … B} a model may return
 * {@code [B, A]} and every substring check would still pass; without reordering the published
 * order and identifiers would follow the model's array rather than the caption.
 */
public final class CollectionContextMapper {

	private final ObjectMapper modelMapper = CollectionContextJson.canonicalMapper();

	/** Validates one schema-valid model response against the caption it was produced from. */
	public CollectionContextExtractionResult validate(String modelJson, String boundedCaption) {
		if (boundedCaption == null || boundedCaption.isEmpty()) {
			throw new IllegalArgumentException("bounded caption must be present");
		}
		if (!ContextEvidenceValidator.isWellFormed(modelJson)) {
			return rejected(ContextReasonCodes.GEMINI_INVALID_JSON);
		}
		JsonNode tree = parseSingleDocument(modelJson);
		if (tree == null) {
			return rejected(ContextReasonCodes.GEMINI_INVALID_JSON);
		}
		ModelOutput output;
		try {
			output = this.modelMapper.treeToValue(tree, ModelOutput.class);
		}
		catch (RuntimeException exception) {
			return rejected(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
		}
		if (output == null
				|| output.collectionContext() == null
				|| output.places() == null
				|| output.places().size() > ContextContract.MAX_PLACE_CONTEXTS
				|| output.collectionContext().collectionRegionText() == null
				|| output.collectionContext().declaredPlaceCount() == null) {
			return rejected(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
		}
		return validateOutput(output, boundedCaption);
	}

	private static CollectionContextExtractionResult validateOutput(
			ModelOutput output, String caption) {
		ModelCollectionContext rawContext = output.collectionContext();
		ContextField regionText = ContextEvidenceValidator.validate(
				rawContext.collectionRegionText().value(),
				rawContext.collectionRegionText().evidenceQuote(),
				caption);
		CollectionContext.DeclaredCount declaredCount = ContextEvidenceValidator.validateCount(
				rawContext.declaredPlaceCount().value(),
				rawContext.declaredPlaceCount().evidenceQuote(),
				caption);
		int mismatches = mismatchCount(regionText) + (declaredCount.hasMismatch() ? 1 : 0);

		List<ModelPlace> rawPlaces = output.places();
		List<NamedPlace> named = new ArrayList<>(rawPlaces.size());
		boolean anyNameDeclared = false;
		for (ModelPlace raw : rawPlaces) {
			if (!isComplete(raw)) {
				return rejected(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
			}
			/*
			 * The NO_CANDIDATE branch is defined by whether the model supplied a place-name
			 * value, not whether it malformed the nullable value/evidence pair. A null value
			 * remains an unnamed item even when a stray quote accompanies it; otherwise an
			 * all-null response is incorrectly promoted to INVALID_OUTPUT.
			 */
			anyNameDeclared = anyNameDeclared || raw.placeName().value() != null;
			ContextField placeName = ContextEvidenceValidator.validate(
					raw.placeName().value(), raw.placeName().evidenceQuote(), caption);
			if (placeName.isPresent()) {
				named.add(new NamedPlace(raw, placeName));
			}
			else {
				mismatches += mismatchCount(placeName);
			}
		}

		CollectionContext collectionContext = CollectionContext.of(regionText, declaredCount);
		if (named.isEmpty()) {
			return withoutPlaces(
					collectionContext,
					anyNameDeclared,
					new ContextExtractionCounts(rawPlaces.size(), 0, 0, mismatches));
		}

		named.sort(Comparator.comparingInt(NamedPlace::nameStart));
		List<ResolvedPlace> resolved = new ArrayList<>(named.size());
		int captionLength = EvidenceOffsets.codePointLength(caption);
		for (int index = 0; index < named.size(); index++) {
			NamedPlace place = named.get(index);
			int spanStart = index == 0 ? 0 : named.get(index - 1).nameEnd();
			int spanEnd = index == named.size() - 1 ? captionLength : named.get(index + 1).nameStart();
			ResolvedPlace hints = resolveHints(
					place,
					caption,
					CaptionWindow.of(spanStart, place.nameStart()),
					CaptionWindow.of(place.nameEnd(), spanEnd));
			mismatches += hints.mismatchedHintCount();
			resolved.add(hints);
		}

		List<ResolvedPlace> distinct = withoutDuplicates(resolved);
		List<PlaceContext> places = new ArrayList<>(distinct.size());
		for (int index = 0; index < distinct.size(); index++) {
			places.add(distinct.get(index).toPlaceContext("pc-" + (index + 1)));
		}
		int duplicates = resolved.size() - distinct.size();
		return new CollectionContextExtractionResult(
				completedOutcome(mismatches, duplicates, declaredCount, places.size()),
				collectionContext,
				places,
				new ContextExtractionCounts(rawPlaces.size(), named.size(), duplicates, mismatches));
	}

	/**
	 * An item whose place name was never declared is dropped without a verdict about the caption,
	 * so a response made only of those says the caption supports no place. A name the caption does
	 * not support is a verdict, and it is this feature's own rather than the provider's, which is
	 * why it is reported as invalid output and keeps no collection context.
	 */
	private static CollectionContextExtractionResult withoutPlaces(
			CollectionContext collectionContext,
			boolean anyNameDeclared,
			ContextExtractionCounts counts) {
		if (anyNameDeclared) {
			return new CollectionContextExtractionResult(
					outcome(ContextExtractionStatus.INVALID_OUTPUT, ContextReasonCodes.EVIDENCE_MISMATCH),
					null,
					List.of(),
					counts);
		}
		return new CollectionContextExtractionResult(
				outcome(ContextExtractionStatus.NO_CANDIDATE, ContextReasonCodes.NO_SUPPORTED_PLACE),
				collectionContext,
				List.of(),
				counts);
	}

	/**
	 * A hint is only accepted from the side of the place name where that kind of hint is written:
	 * a region precedes the name, a branch, address or free note follows it. Without the
	 * direction, {@code 서울 A, 부산 B} would let {@code 부산} describe A, and {@code A 강남점, B}
	 * would reject A's own branch while letting the same quote attach to B.
	 */
	private static ResolvedPlace resolveHints(
			NamedPlace place, String caption, CaptionWindow beforeName, CaptionWindow afterName) {
		ModelPlace raw = place.raw();
		return new ResolvedPlace(
				place.name(),
				hintWithin(raw.branchHint(), caption, afterName),
				hintWithin(raw.regionHint(), caption, beforeName),
				addressHint(raw.addressHint(), caption, afterName),
				hintWithin(raw.contextHint(), caption, afterName));
	}

	private static ContextField hintWithin(ModelField raw, String caption, CaptionWindow window) {
		return ContextEvidenceValidator.validateWithin(
				raw.value(), raw.evidenceQuote(), caption, window);
	}

	/**
	 * The address hint has to look like an address on top of coming from the right side of the
	 * name, because the span alone cannot tell an address apart from a region that happens to
	 * follow it.
	 *
	 * <p>The predicate is applied to both texts the field carries. The published value is what
	 * consumers read as the address, so judging only the quote would let a wider address quote
	 * publish a bare {@code 부산}; the quote is the caption text the value was copied from, so
	 * judging only the value would accept an address lifted out of surrounding non-address text.
	 */
	private static ContextField addressHint(ModelField raw, String caption, CaptionWindow window) {
		ContextField hint = hintWithin(raw, caption, window);
		if (!hint.isPresent()) {
			return hint;
		}
		return AddressShapeV1.matches(hint.value()) && AddressShapeV1.matches(hint.evidence().quote())
				? hint
				: ContextField.mismatched();
	}

	/**
	 * Keeps the first place carrying each identifying tuple. The address is part of that tuple, so
	 * two branches of the same name at different addresses stay two places while a genuinely
	 * repeated entry collapses into one.
	 */
	private static List<ResolvedPlace> withoutDuplicates(List<ResolvedPlace> resolved) {
		Set<String> seen = new LinkedHashSet<>();
		List<ResolvedPlace> distinct = new ArrayList<>(resolved.size());
		for (ResolvedPlace place : resolved) {
			if (seen.add(place.duplicateKey())) {
				distinct.add(place);
			}
		}
		return distinct;
	}

	/** Partial reasons are exclusive and ordered, so one response never reports two of them. */
	private static ContextExtractionOutcome completedOutcome(
			int mismatches,
			int duplicates,
			CollectionContext.DeclaredCount declaredCount,
			int extractedPlaceCount) {
		if (mismatches > 0) {
			return outcome(ContextExtractionStatus.PARTIAL, ContextReasonCodes.EVIDENCE_MISMATCH);
		}
		if (duplicates > 0) {
			return outcome(ContextExtractionStatus.PARTIAL, ContextReasonCodes.DUPLICATE_PLACE_CONTEXT);
		}
		if (declaredCount.isPresent() && declaredCount.value() < extractedPlaceCount) {
			return outcome(ContextExtractionStatus.PARTIAL, ContextReasonCodes.DECLARED_COUNT_CONFLICT);
		}
		if (declaredCount.isPresent() && declaredCount.value() > extractedPlaceCount) {
			return outcome(ContextExtractionStatus.PARTIAL, ContextReasonCodes.DECLARED_COUNT_SHORTFALL);
		}
		return new ContextExtractionOutcome(ContextExtractionStatus.SUCCEEDED, null, false, List.of());
	}

	private static ContextExtractionOutcome outcome(ContextExtractionStatus status, String reasonCode) {
		return new ContextExtractionOutcome(status, reasonCode, false, List.of());
	}

	private static CollectionContextExtractionResult rejected(String reasonCode) {
		return new CollectionContextExtractionResult(
				outcome(ContextExtractionStatus.INVALID_OUTPUT, reasonCode),
				null,
				List.of(),
				ContextExtractionCounts.empty());
	}

	private static boolean isComplete(ModelPlace raw) {
		return raw != null
				&& raw.placeName() != null
				&& raw.branchHint() != null
				&& raw.regionHint() != null
				&& raw.addressHint() != null
				&& raw.contextHint() != null;
	}

	private static int mismatchCount(ContextField field) {
		return field.hasMismatch() ? 1 : 0;
	}

	/** Returns {@code null} unless the text is exactly one well-formed JSON document. */
	private JsonNode parseSingleDocument(String json) {
		try (JsonParser parser = this.modelMapper.tokenStreamFactory()
				.createParser(json.getBytes(StandardCharsets.UTF_8))) {
			if (parser.nextToken() == null) {
				return null;
			}
			JsonNode root = this.modelMapper.readTree(parser);
			return parser.nextToken() == null ? root : null;
		}
		catch (JacksonException exception) {
			return null;
		}
	}

	private record ModelOutput(ModelCollectionContext collectionContext, List<ModelPlace> places) {
	}

	private record ModelCollectionContext(
			ModelField collectionRegionText, ModelCount declaredPlaceCount) {
	}

	private record ModelPlace(
			ModelField placeName,
			ModelField branchHint,
			ModelField regionHint,
			ModelField addressHint,
			ModelField contextHint) {
	}

	private record ModelField(String value, String evidenceQuote) {
	}

	private record ModelCount(BigInteger value, String evidenceQuote) {
	}

	private record NamedPlace(ModelPlace raw, ContextField name) {

		private int nameStart() {
			return this.name.evidence().startCodePoint();
		}

		private int nameEnd() {
			return this.name.evidence().endCodePoint();
		}
	}

	private record ResolvedPlace(
			ContextField placeName,
			ContextField branchHint,
			ContextField regionHint,
			ContextField addressHint,
			ContextField contextHint) {

		private int mismatchedHintCount() {
			return mismatchCount(this.branchHint)
					+ mismatchCount(this.regionHint)
					+ mismatchCount(this.addressHint)
					+ mismatchCount(this.contextHint);
		}

		/**
		 * The identifying tuple, with the context hint left out: a note about a place does not
		 * make it another place. Each part is length-prefixed because normalized values keep their
		 * inner spaces, and a plain separator would let {@code (A B, empty)} collide with
		 * {@code (A, B)}.
		 */
		private String duplicateKey() {
			StringBuilder key = new StringBuilder();
			appendKeyPart(key, ContextContract.duplicateKeyPart(this.placeName.value()));
			appendKeyPart(key, keyPart(this.branchHint));
			appendKeyPart(key, keyPart(this.regionHint));
			appendKeyPart(key, keyPart(this.addressHint));
			return key.toString();
		}

		private static void appendKeyPart(StringBuilder key, String part) {
			key.append(part.length()).append(':').append(part);
		}

		private static String keyPart(ContextField field) {
			return field.isPresent() ? ContextContract.duplicateKeyPart(field.value()) : "";
		}

		private PlaceContext toPlaceContext(String placeContextId) {
			return new PlaceContext(
					placeContextId,
					this.placeName,
					this.branchHint,
					this.regionHint,
					this.addressHint,
					this.contextHint);
		}
	}
}
