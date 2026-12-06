package com.pinpop.placeresolution.infrastructure.context;

import java.math.BigInteger;
import com.pinpop.placeresolution.infrastructure.context.SourceEntryRoles.RoleAnalysis;
import java.util.function.Consumer;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Decision;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Outcome;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Reason;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.pinpop.placeresolution.domain.context.SourceCaptionOwnershipV2;
import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.ContextContract;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionOutcome;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.EvidenceOffsets;
import com.pinpop.placeresolution.application.port.out.context.PlaceContext;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Strict schema adapter and source-owned value normalizer for Gemini source context. */
public final class SourceContextMapperV3 {

	private static final Pattern SUMMARY_STYLE = Pattern.compile(
			"^[^.!?\\r\\n]+요(?:[.!?](?: [^.!?\\r\\n]+요[.!?]?)?)?$");

	private static final String CLOCK_TOKEN = "(?:[01]?[0-9]|2[0-4]):[0-5][0-9]";
	private static final String KOREAN_CLOCK_TOKEN =
			"(?:[01]?[0-9]|2[0-4])\\s*시(?:\\s*[0-5]?[0-9]\\s*분)?";
	private static final String TIME_TOKEN = "(?:" + CLOCK_TOKEN + "|" + KOREAN_CLOCK_TOKEN + ")";

	private static final Pattern BUSINESS_HOURS_EXPRESSION = Pattern.compile(
			"(?:" + TIME_TOKEN + "\\s*(?:[-~–—]|부터)\\s*" + TIME_TOKEN
					+ "(?:\\s*까지)?"
					+ "|(?:영업|운영|오픈|마감|라스트\\s*오더|브레이크\\s*타임|주문\\s*마감)"
					+ "[^\\r\\n]{0,32}" + TIME_TOKEN
					+ "|" + TIME_TOKEN + "[^\\r\\n]{0,32}"
					+ "(?:영업|운영|오픈|마감|라스트\\s*오더|브레이크\\s*타임|주문\\s*마감)"
					+ "|24\\s*시간\\s*(?:영업|운영)|연중무휴|휴무)");

	private static final Pattern STANDALONE_TIME_TOKEN = Pattern.compile(
			"^(?:" + TIME_TOKEN + "|24\\s*시간|휴무)$");

	private static final Pattern KOREAN_PLACE_COUNT_ONLY = Pattern.compile(
			"^(?:한|두|세|네|다섯|여섯|일곱|여덟|아홉|열)\\s*(?:곳|군데)$");

	private static final Pattern AMBIGUOUS_PLACE_REFERENCE = Pattern.compile(
			"(?:(?:둘|셋|두\\s*곳|세\\s*곳|여러\\s*곳)\\s*중"
					+ "|(?:어느|어떤)\\s*(?:곳|가게|매장|지점)"
					+ "|어디인지|(?:한|다른)\\s*곳(?:은|인지))");

	private static final Pattern CONTACT_OR_URL = Pattern.compile(
			"(?i)(?:https?://|www\\.|@[a-z0-9_.]+|(?:^|\\D)0\\d{1,2}[- ]?\\d{3,4}[- ]?\\d{4}(?:$|\\D))");

	private static final Pattern FIRST_PERSON = Pattern.compile(
			"(?<![\\p{L}\\p{N}])(?:저희|저흰|우리|우린|우릴|저|전|제|절|나|난|내|날)"
					+ "(?:에게는|한테는|에게서|한테서|으로|에겐|한텐|"
					+ "끼리는|끼리|겐|게|은|는|이|가|의|를|을|에게|한테|께|도|만|"
					+ "부터|까지|랑|와|과|로)?"
					+ "(?=$|[\\s\\p{P}])");

	private static final List<String> CTA_TOKENS = List.of(
			"저장", "클릭", "방문하세요", "가보세요", "가세요", "와보세요", "드세요", "도장깨기");

	private static final List<String> GENERIC_LABEL_TOKENS = List.of(
			"모음", "모음집", "리스트", "저장", "또간집", "다녀온", "직접 가본", "가본",
			"들른", "방문", "추천");

	private static final List<String> RECOMMENDATION_VISIT_TOKENS = List.of(
			"저장", "또간집", "다녀온", "직접 가본", "가본", "들른", "방문", "추천");

	private static final List<String> NON_OPERATING_DURATION_TOKENS = List.of(
			"숙성", "대기", "웨이팅", "소요", "이동", "촬영", "공연", "행사", "이벤트",
			"팝업", "전시", "상영", "체험");

	private static final List<String> OPERATING_CONTEXT_TOKENS = List.of(
			"영업", "운영", "오픈", "마감", "라스트 오더", "라스트오더", "브레이크 타임",
			"브레이크타임", "주문 마감", "주문마감", "휴무", "연중무휴");

	private static final Set<String> GENERIC_DESCRIPTIVE_TEXT = Set.of(
			"카페", "식당", "맛집", "바", "장소", "여행", "방문", "추천", "모음", "리스트");

	private final ObjectMapper mapper = CollectionContextJson.canonicalMapper();

	private final SourceIdentityMapperV3 identityMapper = new SourceIdentityMapperV3();

	private final SourceContextCanonicalizer canonicalizer = new SourceContextCanonicalizer();

	public SourceContextExtractionResult validate(
			String modelJson,
			String caption,
			SourceContextSnapshot.Extraction extraction) {
		return validate(modelJson, caption, extraction, decision -> { });
	}

	public SourceContextExtractionResult validate(String modelJson, String caption,
			SourceContextSnapshot.Extraction extraction, Consumer<Decision> decisions) {
		if (caption == null || caption.isEmpty()) {
			throw new IllegalArgumentException("Caption must be present");
		}
		if (extraction == null) {
			throw new IllegalArgumentException("extraction metadata must be present");
		}
		if (!ContextEvidenceValidator.isWellFormed(modelJson)
				|| modelJson.getBytes(StandardCharsets.UTF_8).length
						> SourceContextProtocolV3.MAX_OUTPUT_BYTES) {
			return rejected(ContextReasonCodes.GEMINI_INVALID_JSON);
		}
		JsonNode tree = parseSingleDocument(modelJson);
		if (tree == null) {
			return rejected(ContextReasonCodes.GEMINI_INVALID_JSON);
		}
		ModelOutput output;
		try {
			output = this.mapper.treeToValue(tree, ModelOutput.class);
		}
		catch (RuntimeException exception) {
			return rejected(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
		}
		if (!complete(output)) {
			return rejected(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
		}

		RoleAnalysis roles = SourceEntryRoles.validate(tree, caption);
		List<Integer> indexes = new ArrayList<>();
		for (int i = 0; i < output.places().size(); i++) {
			if (!roles.excludedIndexes().contains(i)) indexes.add(i);
			else decisions.accept(new Decision(i, null, "/places/" + i, Outcome.DROPPED, roles.reason(i)));
		}
		ModelOutput retained = new ModelOutput(output.collectionContext(), output.sourcePresentation(),
				output.sharedPlaceClaims(), indexes.stream().map(output.places()::get).toList(), output.nonCandidateMentions());
		boolean requireCompleteAddressNumbers =
				SourceContextProtocolV3.usesQuoteBoundaries(extraction.policyVersion());
		SourceIdentityMapperV3.IdentityResult identity =
				this.identityMapper.validate(identityInputs(retained, requireCompleteAddressNumbers,
						requireCompleteAddressNumbers ? roles.incidentalNameScopes() : Map.of()), caption);
		if (!identity.outcome().carriesContext()) {
			return new SourceContextExtractionResult(
					identity.outcome(), identity.counts(), null, null);
		}

		return validated(retained, caption, extraction, identity, decisions, roles, output.places().size(), indexes);
	}

	private SourceContextExtractionResult validated(
			ModelOutput output,
			String caption,
			SourceContextSnapshot.Extraction extraction,
			SourceIdentityMapperV3.IdentityResult identity, Consumer<Decision> decisions, RoleAnalysis roles, int rawCount, List<Integer> originalIndexes) {
		List<PlaceContext> identities = identity.places();
		int captionLength = EvidenceOffsets.codePointLength(caption);
		int headerEnd = identities.isEmpty()
				? captionLength : placeNameStart(identities.getFirst());
		CaptionWindow header = CaptionWindow.of(0, headerEnd);

		Validation<SourceContextField> region = validateField(
				output.collectionContext().collectionRegionText(), caption, header);
		Validation<SourceContextSnapshot.IntegerField> count = validateCount(
				output.collectionContext().declaredPlaceCount(), caption, header);
		int mismatches = identity.counts().evidenceMismatchFieldCount()
				+ region.mismatches() + count.mismatches();

		SourceContextSnapshot.BooleanField multiPlace = count.value().value() == null
				? new SourceContextSnapshot.BooleanField(null, null, List.of())
				: new SourceContextSnapshot.BooleanField(
						count.value().value() >= 2, count.value().evidenceRef(), List.of());
		SourceContextSnapshot.Collection collection = new SourceContextSnapshot.Collection(
				region.value(), count.value(), multiPlace);

		Validation<SourceContextSnapshot.SourcePresentation> presentation = identities.isEmpty()
				? absentPresentation(output.sourcePresentation())
				: validatePresentation(output.sourcePresentation(), caption, header, region.value());
		mismatches += presentation.mismatches();

		Validation<List<SourceContextSnapshot.SharedPlaceClaim>> shared = identities.isEmpty()
				? absentSharedClaims(output.sharedPlaceClaims())
				: validateSharedClaims(
						output.sharedPlaceClaims(), caption, header,
						count.value().value(), identities.size(), region.value());
		mismatches += shared.mismatches();

		var ownership = SourceCaptionOwnershipV2.layout(caption, identities.stream()
				.map(place -> new SourceCaptionOwnershipV2.Range(placeNameStart(place),
						placeNameStart(place) + EvidenceOffsets.codePointLength(place.placeName().value()))).toList(),
				identity.counts().rawPlaceItemCount(), identity.counts().namedPlaceCount(),
				identity.counts().duplicatePlaceCount());
		List<SourceContextSnapshot.Place> places = new ArrayList<>(identities.size());
		boolean statusMismatch = presentation.statusMismatch();
		for (int index = 0; index < identities.size(); index++) {
			PlaceContext identityPlace = identities.get(index);
			var owner = ownership.descriptionWindow(index);
			int start = owner.start();
			int end = owner.end();
			// Raw assignment survives only this MISS mapping step; never infer it from aggregate persisted counts.
			if (!ownership.single() && ownership.entry(index) == null)
				end = Math.min(end, identity.windowEnds().get(index));
			ModelPlace raw = output.places().get(identity.rawIndexes().get(index));
			Validation<SourceContextSnapshot.PlaceContextDetails> detail =
					validatePlaceContext(raw, caption, CaptionWindow.of(start, end), identityPlace,
							originalIndexes.get(identity.rawIndexes().get(index)), decisions, identities);
			mismatches += detail.mismatches();
			statusMismatch = statusMismatch || detail.statusMismatch();
			SourceContextSnapshot.PlaceContextDetails keptDetails = SourceEntryRoles.withoutIncidentalDetails(
					 detail.value(), roles, originalIndexes.get(identity.rawIndexes().get(index)), identityPlace.placeContextId(), decisions, item -> originalDetailIndex(raw, item, caption));
			boolean addressOnly = raw.placeName().value() == null;
			var storedIdentity = identityContext(identityPlace);
			if (addressOnly) storedIdentity = new SourceContextSnapshot.IdentityContext(SourceContextField.absent(),
					storedIdentity.branchHint(), storedIdentity.regionHint(), storedIdentity.addressHint(), storedIdentity.contextHint());
			var entry = ownership.entry(index);
			CaptionEvidenceRef entryLocator = new CaptionEvidenceRef(EvidenceChannel.CAPTION,
					entry == null ? placeNameStart(identityPlace) : entry.start(),
					entry == null ? placeNameStart(identityPlace) + EvidenceOffsets.codePointLength(identityPlace.placeName().value()) : entry.end());
			places.add(new SourceContextSnapshot.Place(
					identityPlace.placeContextId(),
					index + 1,
					storedIdentity, keptDetails,
					addressOnly ? SourceContextSnapshot.IdentityKind.ADDRESS_ONLY : SourceContextSnapshot.IdentityKind.NAMED,
					entryLocator));
		}

		ContextExtractionCounts counts = new ContextExtractionCounts(
				identity.counts().rawPlaceItemCount(),
				identity.counts().namedPlaceCount(),
				identity.counts().duplicatePlaceCount(),
				mismatches);
		ContextExtractionOutcome outcome = finalOutcome(
				identities, count.value().value(), counts, statusMismatch, identity.outcome());
		int addressOnlyCount = (int) identity.rawIndexes().stream()
				.filter(i -> output.places().get(i).placeName().value() == null).count();
		var qualityCounts = new SourceContextSnapshot.QualityCounts(rawCount,
				identity.counts().namedPlaceCount() - addressOnlyCount, addressOnlyCount, roles.excludedIndexes().size(),
				counts.duplicatePlaceCount(), counts.evidenceMismatchFieldCount());
		SourceContextSnapshot snapshot = new SourceContextSnapshot(
				SourceContextSnapshot.QUALITY_SCHEMA_VERSION,
				extraction,
				new SourceContextSnapshot.ContextExtraction(outcome.status(), outcome.reasonCode(), outcome.retryable(), outcome.warningCodes(),
						counts, qualityCounts, roles.persistedMentions(places)),
				collection,
				presentation.value(),
				shared.value(),
				places);
		try {
			return new SourceContextExtractionResult(
					outcome, counts, snapshot, this.canonicalizer.digests(caption, snapshot));
		}
		catch (SourceContextSnapshotValidatorV3.InvalidSnapshotException exception) {
			return new SourceContextExtractionResult(
					outcome(ContextExtractionStatus.INVALID_OUTPUT, ContextReasonCodes.EVIDENCE_MISMATCH),
					counts, null, null);
		}
	}

    private static int originalDetailIndex(ModelPlace raw, Object item, String caption) {
        List<ModelTextItem> candidates;
        String text;
        CaptionEvidenceRef ref;
        if (item instanceof SourceContextSnapshot.Keyword keyword) {
            candidates=raw.keywords(); text=keyword.text(); ref=keyword.evidenceRef();
        } else if (item instanceof SourceContextSnapshot.BusinessHour hour) {
            candidates=raw.businessHours(); text=hour.text(); ref=hour.evidenceRef();
        } else if (item instanceof SourceContextSnapshot.MentionedItem mention) {
            String quote=EvidenceOffsets.codePointSlice(caption,mention.evidenceRef().startCodePoint(),mention.evidenceRef().endCodePoint());
            for (int i=0;i<raw.mentionedItems().size();i++) {
                var candidate=raw.mentionedItems().get(i);
                if (candidate.type()==mention.type() && candidate.text().equals(mention.text()) && candidate.evidenceQuote().contains(quote)) return i;
            }
            throw new IllegalStateException("accepted detail has no model origin");
        } else throw new IllegalStateException("unsupported accepted detail");
        String quote=EvidenceOffsets.codePointSlice(caption,ref.startCodePoint(),ref.endCodePoint());
        for (int i=0;i<candidates.size();i++) if (candidates.get(i).text().equals(text) && candidates.get(i).evidenceQuote().contains(quote)) return i;
        throw new IllegalStateException("accepted detail has no model origin");
    }

	private static ContextExtractionOutcome finalOutcome(
			List<PlaceContext> places,
			Integer declaredCount,
			ContextExtractionCounts counts,
			boolean statusMismatch,
			ContextExtractionOutcome identityOutcome) {
		if (counts.evidenceMismatchFieldCount() > 0 || statusMismatch) {
			return outcome(ContextExtractionStatus.PARTIAL, ContextReasonCodes.EVIDENCE_MISMATCH);
		}
		if (places.isEmpty()) {
			return outcome(ContextExtractionStatus.NO_CANDIDATE,
					ContextReasonCodes.NO_SUPPORTED_PLACE);
		}
		if (identityOutcome.status() == ContextExtractionStatus.PARTIAL) {
			return identityOutcome;
		}
		if (declaredCount != null && declaredCount < places.size()) {
			return outcome(
					ContextExtractionStatus.PARTIAL, ContextReasonCodes.DECLARED_COUNT_CONFLICT);
		}
		if (declaredCount != null && declaredCount > places.size()) {
			return outcome(
					ContextExtractionStatus.PARTIAL, ContextReasonCodes.DECLARED_COUNT_SHORTFALL);
		}
		return new ContextExtractionOutcome(
				ContextExtractionStatus.SUCCEEDED, null, false, List.of());
	}

	private static SourceContextSnapshot.IdentityContext identityContext(PlaceContext place) {
		return new SourceContextSnapshot.IdentityContext(
				SourceContextField.from(place.placeName()),
				SourceContextField.from(place.branchHint()),
				SourceContextField.from(place.regionHint()),
				SourceContextField.from(place.addressHint()),
				SourceContextField.from(place.contextHint()));
	}

	private static int placeNameStart(PlaceContext place) {
		ContextField field = place.placeName();
		OptionalInt relative = EvidenceOffsets.lowestOccurrenceStart(
				field.evidence().quote(), field.value());
		if (relative.isEmpty()) {
			throw new IllegalArgumentException("validated place name must occur in its evidence");
		}
		return field.evidence().startCodePoint() + relative.getAsInt();
	}

	private static Validation<SourceContextSnapshot.SourcePresentation> absentPresentation(
			ModelSourcePresentation raw) {
		int mismatches = (raw.title().value() == null ? 0 : 1) + raw.tags().size();
		boolean statusMismatch = raw.status()
				!= SourceContextSnapshot.SourcePresentationStatus.NOT_STATED;
		return new Validation<>(
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.NOT_STATED,
						new SourceContextSnapshot.Title(null, List.of()),
						List.of()),
				mismatches,
				statusMismatch);
	}

	private static Validation<SourceContextSnapshot.SourcePresentation> validatePresentation(
			ModelSourcePresentation raw,
			String caption,
			CaptionWindow header,
			SourceContextField collectionRegion) {
		Validation<SourceContextSnapshot.Title> title = validateTitle(raw.title(), caption, CaptionWindow.of(0, EvidenceOffsets.codePointLength(caption)));
		List<ValidatedItem<SourceContextSnapshot.Tag>> tags = new ArrayList<>();
		int mismatches = title.mismatches();
		for (ModelTag rawTag : raw.tags()) {
			Validation<SourceContextSnapshot.Tag> tag =
					validateTag(rawTag, caption, header, collectionRegion);
			mismatches += tag.mismatches();
			if (tag.value() != null) {
				tags.add(new ValidatedItem<>(tag.value(), tag.value().evidenceRef().startCodePoint()));
			}
		}
		tags.sort(Comparator.comparingInt(ValidatedItem<SourceContextSnapshot.Tag>::offset)
				.thenComparing(item -> item.value().type().ordinal()));
		List<SourceContextSnapshot.Tag> distinct = distinct(
				tags,
				item -> item.type() + "\u0000" + ContextContract.duplicateKeyPart(item.text()));
		mismatches += tags.size() - distinct.size();
		if (distinct.size() > 4) {
			mismatches += distinct.size() - 4;
			distinct = distinct.stream().limit(4).toList();
		}
		SourceContextSnapshot.SourcePresentationStatus status =
				title.value().value() != null || !distinct.isEmpty()
						? SourceContextSnapshot.SourcePresentationStatus.AVAILABLE
						: SourceContextSnapshot.SourcePresentationStatus.NOT_STATED;
		boolean statusMismatch = raw.status() != status;
		return new Validation<>(new SourceContextSnapshot.SourcePresentation(
				status, title.value(), distinct), mismatches, statusMismatch);
	}

	private static Validation<SourceContextSnapshot.Title> validateTitle(
			ModelTitle raw, String caption, CaptionWindow header) {
		if (raw.value() == null && raw.evidenceQuotes().isEmpty()) {
			return Validation.valid(new SourceContextSnapshot.Title(null, List.of()));
		}
		if (raw.value() == null
				|| raw.evidenceQuotes().isEmpty()
				|| !validPresentationText(raw.value(), 240)
				|| containsAny(raw.value(), CTA_TOKENS)
				|| containsAny(raw.value(), RECOMMENDATION_VISIT_TOKENS)
				|| genericOnlyTitle(raw.value())
				|| FIRST_PERSON.matcher(raw.value()).find()) {
			return Validation.mismatch(new SourceContextSnapshot.Title(null, List.of()));
		}
		List<CaptionEvidenceRef> refs = locateQuotes(raw.evidenceQuotes(), caption, header);
		if (refs == null || refs.size() != raw.evidenceQuotes().size())
			return Validation.mismatch(new SourceContextSnapshot.Title(null, List.of()));
		List<CaptionEvidenceRef> stored = refs.stream()
				.sorted(Comparator.comparingInt(CaptionEvidenceRef::startCodePoint)
						.thenComparingInt(CaptionEvidenceRef::endCodePoint)).limit(3).toList();
		return SourceCaptionOwnershipV2.titleContentSupported(raw.value(), stored.stream()
				.map(ref -> EvidenceOffsets.codePointSlice(caption, ref.startCodePoint(), ref.endCodePoint())).toList())
				? new Validation<>(new SourceContextSnapshot.Title(raw.value(), stored),
						Math.max(0, raw.evidenceQuotes().size() - stored.size()), false)
				: Validation.mismatch(new SourceContextSnapshot.Title(null, List.of()));
	}

	private static Validation<SourceContextSnapshot.Tag> validateTag(
			ModelTag raw,
			String caption,
			CaptionWindow header,
			SourceContextField collectionRegion) {
		LocatedText located = locateText(raw.text(), raw.evidenceQuote(), caption,
				raw.type() == SourceContextSnapshot.TagType.REGION ? header
						: CaptionWindow.of(0, EvidenceOffsets.codePointLength(caption)), 64);
		if (located == null || !validPresentationText(raw.text(), 64)
                || containsAny(raw.text(), GENERIC_LABEL_TOKENS)) {
			return Validation.mismatch(null);
		}
		if (raw.type() == SourceContextSnapshot.TagType.REGION
				&& (!collectionRegion.isPresent()
						|| !raw.text().equals(collectionRegion.value())
						|| !located.ref().equals(collectionRegion.evidenceRef()))) {
			return Validation.mismatch(null);
		}
		return Validation.valid(new SourceContextSnapshot.Tag(
				raw.type(), raw.text(), located.ref()));
	}

	private static Validation<List<SourceContextSnapshot.SharedPlaceClaim>> absentSharedClaims(
			List<ModelSharedClaim> raw) {
		return new Validation<>(List.of(), raw.size(), false);
	}

	private static Validation<List<SourceContextSnapshot.SharedPlaceClaim>> validateSharedClaims(
			List<ModelSharedClaim> raw,
			String caption,
			CaptionWindow header,
			Integer declaredCount,
			int placeCount,
			SourceContextField collectionRegion) {
		boolean countAllows = declaredCount != null && declaredCount >= 2
				&& declaredCount == placeCount;
		List<ValidatedItem<SourceContextSnapshot.SharedPlaceClaim>> accepted = new ArrayList<>();
		int mismatches = 0;
		for (ModelSharedClaim claim : raw) {
			LocatedText located = locateText(
					claim.text(), claim.evidenceQuote(), caption, header, 256);
			if (!countAllows
					|| located == null
					|| isStructuralSharedClaim(claim.text(), collectionRegion)
					|| isGenericDescriptiveText(claim.text())
					|| containsAny(claim.text(), GENERIC_LABEL_TOKENS)
					|| containsAny(claim.text(), CTA_TOKENS)) {
				mismatches++;
				continue;
			}
			accepted.add(new ValidatedItem<>(
					new SourceContextSnapshot.SharedPlaceClaim(
							claim.attributeType(), claim.text(), located.ref()),
					located.ref().startCodePoint()));
		}
		accepted.sort(Comparator.comparingInt(
				ValidatedItem<SourceContextSnapshot.SharedPlaceClaim>::offset)
				.thenComparing(item -> item.value().attributeType().ordinal()));
		List<SourceContextSnapshot.SharedPlaceClaim> distinct = distinct(
				accepted,
				item -> item.attributeType() + "\u0000"
						+ ContextContract.duplicateKeyPart(item.text()));
		mismatches += accepted.size() - distinct.size();
		if (distinct.size() > 3) {
			mismatches += distinct.size() - 3;
			distinct = distinct.stream().limit(3).toList();
		}
		return new Validation<>(distinct, mismatches, false);
	}

	private static Validation<SourceContextSnapshot.PlaceContextDetails> validatePlaceContext(
			ModelPlace raw,
			String caption,
			CaptionWindow window,
			PlaceContext identity, int modelIndex, Consumer<Decision> decisions,
			List<PlaceContext> allIdentities) {
		Consumer<Decision> scoped = decisions;
		String path = "/places/" + modelIndex;
		scoped.accept(new Decision(modelIndex, identity.placeContextId(), path, Outcome.ACCEPTED, Reason.NONE));
		Validation<SourceContextSnapshot.Summary> summary =
				validateSummary(raw.summary(), caption, window, identity, allIdentities);
		scoped.accept(new Decision(modelIndex, identity.placeContextId(), path + "/summary",
				summary.value() != null ? Outcome.ACCEPTED : raw.summary().value() == null ? Outcome.NOT_STATED : Outcome.DROPPED,
				summary.value() != null ? Reason.NONE : raw.summary().value() == null ? Reason.MODEL_NOT_STATED : summary.reason()));
		Validation<List<SourceContextSnapshot.Keyword>> keywords = validateTextItems(
				raw.keywords(), caption, window, 64,
				located -> new SourceContextSnapshot.Keyword(located.text(), located.ref()),
				identity, allIdentities, modelIndex, decisions);
		Validation<List<SourceContextSnapshot.MentionedItem>> items =
				validateMentionedItems(raw.mentionedItems(), caption, window, identity,
						allIdentities, modelIndex, decisions);
		Validation<List<SourceContextSnapshot.BusinessHour>> hours =
				validateBusinessHours(raw.businessHours(), caption, window);
		Validation<List<CaptionEvidenceRef>> ambiguity = validateAmbiguity(
				raw.attribution().ambiguousEvidenceQuotes(), caption, window, identity);

		int mismatches = summary.mismatches() + keywords.mismatches()
				+ items.mismatches() + hours.mismatches() + ambiguity.mismatches();
		boolean available = summary.value() != null
				|| !keywords.value().isEmpty() || !items.value().isEmpty();
		SourceContextSnapshot.PlaceContextStatus status;
		if (available) {
			status = SourceContextSnapshot.PlaceContextStatus.AVAILABLE;
		}
		else if (!ambiguity.value().isEmpty()) {
			status = SourceContextSnapshot.PlaceContextStatus.AMBIGUOUS_ATTRIBUTION;
		}
		else {
			status = SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE;
		}
		boolean statusMismatch = raw.attribution().status() != status;
		return new Validation<>(new SourceContextSnapshot.PlaceContextDetails(
				status,
				available ? summary.value() : null,
				available ? keywords.value() : List.of(),
				available ? items.value() : List.of(),
				hours.value()), mismatches, statusMismatch);
	}

	private static Validation<SourceContextSnapshot.Summary> validateSummary(
			ModelSummary raw,
			String caption,
			CaptionWindow window,
			PlaceContext identity,
			List<PlaceContext> allIdentities) {
		if (raw.value() == null && raw.evidenceQuotes().isEmpty()) {
			return Validation.valid(null);
		}
		if (raw.value() == null
				|| raw.evidenceQuotes().isEmpty()
				|| !validSummaryText(raw.value())
				|| raw.evidenceQuotes().stream()
					.noneMatch(quote -> descriptiveText(quote, identity))) {
			return Validation.mismatch(null, Reason.NON_DESCRIPTIVE_TEXT);
		}
		List<String> retainedQuotes = raw.evidenceQuotes().stream().limit(3).toList();
		List<CaptionEvidenceRef> refs = locateSummaryQuotes(
				retainedQuotes, caption, window, identity, allIdentities);
		return refs == null || refs.size() != retainedQuotes.size()
				|| refs.stream().noneMatch(ref -> !identityOnlyRange(caption, ref, identity)
						&& descriptiveText(EvidenceOffsets.codePointSlice(caption, ref.startCodePoint(), ref.endCodePoint()), identity))
				? Validation.mismatch(null, raw.evidenceQuotes().stream().allMatch(caption::contains)
						? Reason.OUTSIDE_ENTRY : Reason.EVIDENCE_NOT_FOUND)
				: new Validation<>(new SourceContextSnapshot.Summary(raw.value(), refs),
						Math.max(0, raw.evidenceQuotes().size() - refs.size()), false);
	}

	private static Validation<List<SourceContextSnapshot.Keyword>> validateTextItems(
			List<ModelTextItem> raw,
			String caption,
			CaptionWindow window,
			int maximumBytes,
			Function<LocatedText, SourceContextSnapshot.Keyword> factory,
			PlaceContext identity, List<PlaceContext> allIdentities,
			int modelIndex, Consumer<Decision> decisions) {
		List<ValidatedItem<SourceContextSnapshot.Keyword>> accepted = new ArrayList<>();
		int mismatches = 0;
		int itemIndex = -1;
		for (ModelTextItem item : raw) {
			itemIndex++;
			LocatedText located = locateDescriptive(
					item.text(), item.evidenceQuote(), caption, window, maximumBytes,
					identity, allIdentities);
			if (located == null || !descriptiveText(item.text(), identity)
					|| !SourceCaptionOwnershipV2.keywordPhrase(item.text())) {
				mismatches++;
				decisions.accept(new Decision(modelIndex, identity.placeContextId(), "/places/" + modelIndex + "/keywords/" + itemIndex,
						Outcome.DROPPED, !descriptiveText(item.text(), identity)
								|| !SourceCaptionOwnershipV2.keywordPhrase(item.text()) ? Reason.NON_DESCRIPTIVE_TEXT
								: caption.contains(item.evidenceQuote()) ? Reason.OUTSIDE_ENTRY : Reason.EVIDENCE_NOT_FOUND));
				continue;
			}
			String duplicateKey = ContextContract.duplicateKeyPart(item.text());
			if (accepted.stream().anyMatch(value -> ContextContract.duplicateKeyPart(
					value.value().text()).equals(duplicateKey))) {
				mismatches++;
				decisions.accept(new Decision(modelIndex, identity.placeContextId(), "/places/" + modelIndex + "/keywords/" + itemIndex,
						Outcome.DROPPED, Reason.DUPLICATE));
				continue;
			}
			if (accepted.size() >= 5) {
				mismatches++;
				decisions.accept(new Decision(modelIndex, identity.placeContextId(), "/places/" + modelIndex + "/keywords/" + itemIndex,
						Outcome.DROPPED, Reason.CAP_EXCEEDED));
				continue;
			}
			decisions.accept(new Decision(modelIndex, identity.placeContextId(), "/places/" + modelIndex + "/keywords/" + itemIndex,
					Outcome.ACCEPTED, Reason.NONE));
			accepted.add(new ValidatedItem<>(factory.apply(located), located.ref().startCodePoint()));
		}
		accepted.sort(Comparator.comparingInt(
				ValidatedItem<SourceContextSnapshot.Keyword>::offset));
		List<SourceContextSnapshot.Keyword> distinct = distinct(
				accepted, item -> ContextContract.duplicateKeyPart(item.text()));
		mismatches += accepted.size() - distinct.size();
		return new Validation<>(distinct, mismatches, false);
	}

	private static Validation<List<SourceContextSnapshot.MentionedItem>> validateMentionedItems(
			List<ModelMentionedItem> raw,
			String caption,
			CaptionWindow window,
			PlaceContext identity, List<PlaceContext> allIdentities,
			int modelIndex, Consumer<Decision> decisions) {
		List<ValidatedItem<SourceContextSnapshot.MentionedItem>> accepted = new ArrayList<>();
		int mismatches = 0;
		int itemIndex = -1;
		for (ModelMentionedItem item : raw) {
			itemIndex++;
			LocatedText located = locateDescriptive(
					item.text(), item.evidenceQuote(), caption, window, 128,
					identity, allIdentities);
			boolean supported = mentionedItemText(item.text(), identity);
			if (located == null || !supported) {
				mismatches++;
				decisions.accept(new Decision(modelIndex, identity.placeContextId(), "/places/" + modelIndex + "/mentionedItems/" + itemIndex,
						Outcome.DROPPED, !supported ? Reason.NON_DESCRIPTIVE_TEXT
								: caption.contains(item.evidenceQuote()) ? Reason.OUTSIDE_ENTRY : Reason.EVIDENCE_NOT_FOUND));
				continue;
			}
			String duplicateKey = item.type() + "\u0000" + ContextContract.duplicateKeyPart(item.text());
			if (accepted.stream().anyMatch(value -> (value.value().type() + "\u0000"
					+ ContextContract.duplicateKeyPart(value.value().text())).equals(duplicateKey))) {
				mismatches++;
				decisions.accept(new Decision(modelIndex, identity.placeContextId(), "/places/" + modelIndex + "/mentionedItems/" + itemIndex,
						Outcome.DROPPED, Reason.DUPLICATE));
				continue;
			}
			if (accepted.size() >= 8) {
				mismatches++;
				decisions.accept(new Decision(modelIndex, identity.placeContextId(), "/places/" + modelIndex + "/mentionedItems/" + itemIndex,
						Outcome.DROPPED, Reason.CAP_EXCEEDED));
				continue;
			}
			decisions.accept(new Decision(modelIndex, identity.placeContextId(), "/places/" + modelIndex + "/mentionedItems/" + itemIndex,
					Outcome.ACCEPTED, Reason.NONE));
			accepted.add(new ValidatedItem<>(new SourceContextSnapshot.MentionedItem(
					item.type(), item.text(), located.ref()), located.ref().startCodePoint()));
		}
		accepted.sort(Comparator.comparingInt(
				ValidatedItem<SourceContextSnapshot.MentionedItem>::offset)
				.thenComparing(item -> item.value().type().ordinal()));
		List<SourceContextSnapshot.MentionedItem> distinct = distinct(
				accepted,
				item -> item.type() + "\u0000" + ContextContract.duplicateKeyPart(item.text()));
		mismatches += accepted.size() - distinct.size();
		return new Validation<>(distinct, mismatches, false);
	}

	private static Validation<List<SourceContextSnapshot.BusinessHour>> validateBusinessHours(
			List<ModelTextItem> raw, String caption, CaptionWindow window) {
		List<ValidatedItem<SourceContextSnapshot.BusinessHour>> accepted = new ArrayList<>();
		int mismatches = 0;
		for (ModelTextItem item : raw) {
			LocatedText located = locateHours(
					item.text(), item.evidenceQuote(), caption, window);
			if (located == null
					|| !isBusinessHoursExpression(item.text(), item.evidenceQuote())) {
				mismatches++;
				continue;
			}
			String duplicateKey = ContextContract.duplicateKeyPart(item.text());
			if (accepted.stream().anyMatch(value -> ContextContract.duplicateKeyPart(
					value.value().text()).equals(duplicateKey))) {
				mismatches++;
				continue;
			}
			if (accepted.size() >= 4) {
				mismatches++;
				continue;
			}
			accepted.add(new ValidatedItem<>(new SourceContextSnapshot.BusinessHour(
					item.text(), located.ref()), located.ref().startCodePoint()));
		}
		accepted.sort(Comparator.comparingInt(
				ValidatedItem<SourceContextSnapshot.BusinessHour>::offset));
		List<SourceContextSnapshot.BusinessHour> distinct = distinct(
				accepted, item -> ContextContract.duplicateKeyPart(item.text()));
		mismatches += accepted.size() - distinct.size();
		return new Validation<>(distinct, mismatches, false);
	}

	private static Validation<List<CaptionEvidenceRef>> validateAmbiguity(
			List<String> raw,
			String caption,
			CaptionWindow window,
			PlaceContext identity) {
		List<CaptionEvidenceRef> accepted = new ArrayList<>();
		int mismatches = 0;
		for (String quote : raw) {
			CaptionEvidenceRef ref = locateQuote(quote, caption, window);
			if (ref == null
					|| !descriptiveText(quote, identity)
					|| !AMBIGUOUS_PLACE_REFERENCE.matcher(quote).find()) {
				mismatches++;
			}
			else if (accepted.contains(ref) || accepted.size() >= 3) {
				mismatches++;
			}
			else {
				accepted.add(ref);
			}
		}
		accepted.sort(Comparator.comparingInt(CaptionEvidenceRef::startCodePoint));
		List<CaptionEvidenceRef> distinct = accepted.stream().distinct().toList();
		mismatches += accepted.size() - distinct.size();
		return new Validation<>(distinct, mismatches, false);
	}

	private static boolean descriptiveText(String text, PlaceContext identity) {
		return SourceCaptionOwnershipV2.descriptiveEvidence(text,
				identityValues(identity));
	}

	private static boolean mentionedItemText(String text, PlaceContext identity) {
		return SourceCaptionOwnershipV2.mentionedItemEvidence(text, identityValues(identity));
	}

	private static List<String> identityValues(PlaceContext identity) {
		return List.of(identity.placeName(), identity.branchHint(), identity.regionHint(), identity.addressHint()).stream()
				.filter(ContextField::isPresent).map(ContextField::value).toList();
	}

	private static boolean isGenericDescriptiveText(String text) {
		return GENERIC_DESCRIPTIVE_TEXT.contains(
				ContextContract.normalizeCompact(text).toLowerCase(Locale.ROOT));
	}

	private static boolean isStructuralSharedClaim(
			String text, SourceContextField collectionRegion) {
		String normalized = ContextContract.normalizeCompact(text);
		if (ContextContract.parseDeclaredPlaceCount(normalized).isPresent()
				|| KOREAN_PLACE_COUNT_ONLY.matcher(normalized).matches()) {
			return true;
		}
		if (!collectionRegion.isPresent()) {
			return false;
		}
		String region = ContextContract.normalizeCompact(collectionRegion.value());
		return normalized.equals(region)
				|| normalized.matches(Pattern.quote(region)
						+ "(?:은|는|이|가|을|를|에|에서|의|와|과|로|으로|도|만|"
						+ "에는|에선|에서는|엔|지역|일대)");
	}

	private static boolean isBusinessHoursExpression(String text, String evidenceQuote) {
		if (!BUSINESS_HOURS_EXPRESSION.matcher(text).find()) {
			return false;
		}
		String evidence = ContextContract.normalizeCompact(evidenceQuote);
		return containsAny(evidence, OPERATING_CONTEXT_TOKENS)
				|| !containsAny(evidence, NON_OPERATING_DURATION_TOKENS);
	}

	private static boolean isNonDescriptiveTimeToken(String text) {
		return STANDALONE_TIME_TOKEN.matcher(
				ContextContract.normalizeCompact(text)).matches();
	}

	private static boolean genericOnlyTitle(String value) {
		String normalized = ContextContract.normalizeCompact(value)
				.toLowerCase(Locale.ROOT)
				.replace("모음집", "")
				.replace("모음", "")
				.replace("리스트", "")
				.strip();
		return normalized.isEmpty() || GENERIC_DESCRIPTIVE_TEXT.contains(normalized);
	}

	private static boolean validSummaryText(String value) {
		return validText(value, 600)
				&& value.equals(ContextContract.trimContractWhitespace(value))
				&& SUMMARY_STYLE.matcher(value).matches()
				&& !containsForbiddenPresentationCodePoint(value)
				&& !FIRST_PERSON.matcher(value).find();
	}

	private static boolean validPresentationText(String value, int maxBytes) {
		return validText(value, maxBytes)
				&& value.equals(ContextContract.trimContractWhitespace(value))
				&& !value.contains("\n")
				&& !value.contains("\r")
				&& !containsForbiddenPresentationCodePoint(value);
	}

	private static boolean validText(String value, int maxBytes) {
		return wellFormedNonblank(value)
				&& value.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
	}

	private static boolean wellFormedNonblank(String value) {
		return ContextEvidenceValidator.isV2WellFormed(value)
				&& !ContextContract.trimContractWhitespace(value).isEmpty();
	}

	private static boolean containsForbiddenPresentationCodePoint(String value) {
		if (value.indexOf('#') >= 0) {
			return true;
		}
		for (int index = 0; index < value.length(); ) {
			int codePoint = value.codePointAt(index);
			index += Character.charCount(codePoint);
			int type = Character.getType(codePoint);
			if (type == Character.CONTROL
					|| type == Character.FORMAT
					|| type == Character.OTHER_SYMBOL) {
				return true;
			}
		}
		return false;
	}

	private static Validation<SourceContextField> validateField(
			ModelField raw, String caption, CaptionWindow window) {
		if (raw.value() == null && raw.evidenceQuote() == null) {
			return Validation.valid(SourceContextField.absent());
		}
		LocatedText located = locateText(
				raw.value(), raw.evidenceQuote(), caption, window, Integer.MAX_VALUE);
		return located == null
				? Validation.mismatch(SourceContextField.mismatched())
				: Validation.valid(new SourceContextField(
						raw.value(), located.ref(), List.of()));
	}

	private static Validation<SourceContextSnapshot.IntegerField> validateCount(
			ModelCount raw, String caption, CaptionWindow window) {
		if (raw.value() == null && raw.evidenceQuote() == null) {
			return Validation.valid(new SourceContextSnapshot.IntegerField(
					null, null, List.of()));
		}
		if (raw.value() == null || !wellFormedNonblank(raw.evidenceQuote())) {
			return countMismatch();
		}
		OptionalInt parsed = ContextContract.parseDeclaredPlaceCount(raw.evidenceQuote());
		CaptionEvidenceRef ref = locateQuote(raw.evidenceQuote(), caption, window);
		if (parsed.isEmpty()
				|| !BigInteger.valueOf(parsed.getAsInt()).equals(raw.value())
				|| ref == null) {
			return countMismatch();
		}
		return Validation.valid(new SourceContextSnapshot.IntegerField(
				parsed.getAsInt(), ref, List.of()));
	}

	private static Validation<SourceContextSnapshot.IntegerField> countMismatch() {
		return Validation.mismatch(new SourceContextSnapshot.IntegerField(
				null, null, List.of(ContextContract.WARNING_EVIDENCE_MISMATCH)));
	}

	private static LocatedText locateText(String text, String quote, String caption,
			CaptionWindow window, int maxBytes) {
		if (!validText(text, maxBytes)) return null;
		var ref = SourceCaptionOwnershipV2.copiedWithin(caption, text, quote,
				new SourceCaptionOwnershipV2.Bounds(window.start(), window.end()));
		return ref == null ? null : new LocatedText(text,
				new CaptionEvidenceRef(EvidenceChannel.CAPTION, ref.startCodePoint(), ref.endCodePoint()));
	}

	private static LocatedText locateDescriptive(String text, String quote, String caption,
			CaptionWindow window, int maxBytes, PlaceContext identity,
			List<PlaceContext> allIdentities) {
		if (!validText(text, maxBytes)) return null;
		var owner = new SourceCaptionOwnershipV2.Bounds(window.start(), window.end());
		String placeName = identity.placeName().isPresent() ? identity.placeName().value() : null;
		List<String> allPlaceNames = allIdentities.stream().map(PlaceContext::placeName)
				.filter(ContextField::isPresent).map(ContextField::value).toList();
		java.util.function.Predicate<SourceCaptionOwnershipV2.Range> allowed = range -> (owner.contains(range)
				|| SourceCaptionOwnershipV2.selfIdentifyingScope(
						caption, range, placeName, allPlaceNames))
				&& List.of(identity.placeName(), identity.branchHint(), identity.regionHint(), identity.addressHint())
						.stream().filter(ContextField::isPresent).noneMatch(field ->
								range.startCodePoint() >= field.evidence().startCodePoint()
								&& range.endCodePoint() <= field.evidence().endCodePoint());
		if (SourceCaptionOwnershipV2.copiedCandidates(caption, text, quote).stream().noneMatch(allowed)) return null;
		var ref = SourceCaptionOwnershipV2.copiedCandidates(caption, text, text).stream()
				.filter(allowed).findFirst().orElse(null);
		return ref == null ? null : new LocatedText(text,
				new CaptionEvidenceRef(EvidenceChannel.CAPTION, ref.startCodePoint(), ref.endCodePoint()));
	}

	private static LocatedText locateHours(String text, String quote, String caption, CaptionWindow window) {
		if (!validText(text, 256) || !validText(quote, 1_024)
				|| !ContextContract.trimContractWhitespace(quote).contains(text)) return null;
		CaptionEvidenceRef ref = locateQuote(quote, caption, window);
		return ref == null ? null : new LocatedText(text, ref);
	}

	private static boolean identityOnlyRange(String caption, CaptionEvidenceRef ref, PlaceContext identity) {
		return List.of(identity.placeName(), identity.branchHint(), identity.regionHint(), identity.addressHint())
				.stream().filter(ContextField::isPresent).anyMatch(field ->
						SourceCaptionOwnershipV2.identityOnlySummaryRange(caption,
								new SourceCaptionOwnershipV2.Range(ref.startCodePoint(), ref.endCodePoint()),
								new SourceCaptionOwnershipV2.Range(field.evidence().startCodePoint(), field.evidence().endCodePoint())));
	}

	private static List<CaptionEvidenceRef> locateSummaryQuotes(
			List<String> quotes, String caption, CaptionWindow window, PlaceContext identity,
			List<PlaceContext> allIdentities) {
		List<CaptionEvidenceRef> refs = new ArrayList<>();
		for (String quote : quotes) {
			if (!wellFormedNonblank(quote) || quote.getBytes(StandardCharsets.UTF_8).length > 1_024) return null;
			CaptionEvidenceRef first = locateQuote(quote, caption, window);
			if (first == null) {
				String placeName = identity.placeName().isPresent()
						? identity.placeName().value() : null;
				if (!SourceCaptionOwnershipV2.selfIdentifiesOnly(
						quote, placeName,
						allIdentities.stream().map(PlaceContext::placeName)
								.filter(ContextField::isPresent).map(ContextField::value).toList())) {
					return null;
				}
				first = locateQuote(quote, caption,
						CaptionWindow.of(0, EvidenceOffsets.codePointLength(caption)));
				if (first == null) return null;
				refs.add(first);
				continue;
			}
			CaptionEvidenceRef selected = first;
			for (int start = caption.indexOf(quote, caption.offsetByCodePoints(0, window.start())); start >= 0;
					start = caption.indexOf(quote, start + 1)) {
				int offset = caption.codePointCount(0, start);
				int end = offset + EvidenceOffsets.codePointLength(quote);
				if (end > window.end()) break;
				CaptionEvidenceRef candidate = new CaptionEvidenceRef(EvidenceChannel.CAPTION, offset, end);
				if (!identityOnlyRange(caption, candidate, identity)) { selected = candidate; break; }
			}
			refs.add(selected);
		}
		refs.sort(Comparator.comparingInt(CaptionEvidenceRef::startCodePoint));
		return refs.stream().distinct().toList();
	}

	private static List<CaptionEvidenceRef> locateQuotes(
			List<String> quotes, String caption, CaptionWindow window) {
		List<CaptionEvidenceRef> refs = new ArrayList<>(quotes.size());
		for (String quote : quotes) {
			if (!wellFormedNonblank(quote)
					|| quote.getBytes(StandardCharsets.UTF_8).length > 1_024) {
				return null;
			}
			CaptionEvidenceRef ref = locateQuote(quote, caption, window);
			if (ref == null) {
				return null;
			}
			refs.add(ref);
		}
		refs.sort(Comparator.comparingInt(CaptionEvidenceRef::startCodePoint));
		return refs.stream().distinct().toList();
	}

	private static CaptionEvidenceRef locateQuote(
			String quote, String caption, CaptionWindow window) {
		if (!wellFormedNonblank(quote) || window.isEmpty()) {
			return null;
		}
		String windowText = window.textOf(caption);
		OptionalInt relative = EvidenceOffsets.lowestOccurrenceStart(windowText, quote);
		if (relative.isEmpty()) {
			return null;
		}
		int start = window.start() + relative.getAsInt();
		return new CaptionEvidenceRef(
				EvidenceChannel.CAPTION, start, start + EvidenceOffsets.codePointLength(quote));
	}

	private static List<SourceIdentityMapperV3.IdentityInput> identityInputs(
			ModelOutput output, boolean requireCompleteAddressNumbers,
			Map<String, List<SourceCaptionOwnershipV2.Bounds>> incidentalNameScopes) {
		return output.places().stream().map(place -> new SourceIdentityMapperV3.IdentityInput(
				identityField(place.placeName().value() == null ? place.addressHint() : place.placeName()),
				identityField(place.branchHint()),
				identityField(place.regionHint()),
				identityField(place.addressHint()),
				identityField(place.contextHint()), place.placeName().value() == null, requireCompleteAddressNumbers,
				place.placeName().value() == null ? List.of()
						: incidentalNameScopes.getOrDefault(place.placeName().value(), List.of()))).toList();
	}

	private static SourceIdentityMapperV3.FieldInput identityField(ModelField field) {
		return new SourceIdentityMapperV3.FieldInput(field.value(), field.evidenceQuote());
	}

	private static <T> List<T> distinct(
			List<ValidatedItem<T>> values, Function<T, String> keyFunction) {
		Set<String> seen = new LinkedHashSet<>();
		List<T> distinct = new ArrayList<>();
		for (ValidatedItem<T> value : values) {
			if (seen.add(keyFunction.apply(value.value()))) {
				distinct.add(value.value());
			}
		}
		return List.copyOf(distinct);
	}

	private static boolean containsAny(String value, List<String> tokens) {
		return tokens.stream().anyMatch(value::contains);
	}

	private static boolean complete(ModelOutput output) {
		if (output == null
				|| output.collectionContext() == null
				|| output.sourcePresentation() == null
				|| output.sharedPlaceClaims() == null
				|| output.places() == null || output.nonCandidateMentions() == null || output.nonCandidateMentions().size() > 10
				|| output.places().size() > 10
				|| !paired(output.collectionContext().collectionRegionText())
				|| output.collectionContext().declaredPlaceCount() == null
				|| (output.collectionContext().declaredPlaceCount().value() == null)
						!= (output.collectionContext().declaredPlaceCount().evidenceQuote() == null)
				|| output.sourcePresentation().status() == null
				|| output.sourcePresentation().title() == null
				|| output.sourcePresentation().title().evidenceQuotes() == null
				|| (output.sourcePresentation().title().value() == null)
						!= output.sourcePresentation().title().evidenceQuotes().isEmpty()
				|| output.sourcePresentation().title().evidenceQuotes().stream()
					.anyMatch(java.util.Objects::isNull)
				|| output.sourcePresentation().tags() == null) {
			return false;
		}
		return output.sharedPlaceClaims().stream().allMatch(item -> item != null
				&& item.attributeType() != null
				&& item.text() != null
				&& item.evidenceQuote() != null)
				&& output.sourcePresentation().tags().stream().allMatch(item -> item != null
						&& item.type() != null
						&& item.text() != null
						&& item.evidenceQuote() != null)
				&& output.places().stream().allMatch(SourceContextMapperV3::completePlace);
	}

	private static boolean paired(ModelField field) {
		return field != null && (field.value() == null) == (field.evidenceQuote() == null);
	}

	private static boolean completePlace(ModelPlace place) {
		return place != null
				&& (place.entryEvidenceQuote() == null || validText(place.entryEvidenceQuote(), 8192))
				&& paired(place.placeName())
				&& paired(place.branchHint())
				&& paired(place.regionHint())
				&& paired(place.addressHint())
				&& paired(place.contextHint())
				&& place.attribution() != null
				&& place.attribution().status() != null
				&& place.attribution().ambiguousEvidenceQuotes() != null
				&& place.attribution().ambiguousEvidenceQuotes().stream()
					.noneMatch(java.util.Objects::isNull)
				&& place.summary() != null
				&& place.summary().evidenceQuotes() != null
				&& (place.summary().value() == null)
						== place.summary().evidenceQuotes().isEmpty()
				&& place.summary().evidenceQuotes().stream()
					.noneMatch(java.util.Objects::isNull)
				&& place.keywords() != null
				&& place.mentionedItems() != null
				&& place.businessHours() != null
				&& place.keywords().stream().allMatch(item -> item != null
						&& item.text() != null && item.evidenceQuote() != null)
				&& place.mentionedItems().stream().allMatch(item -> item != null
						&& item.type() != null
						&& item.text() != null
						&& item.evidenceQuote() != null)
				&& place.businessHours().stream().allMatch(item -> item != null
						&& item.text() != null && item.evidenceQuote() != null);
	}

	private JsonNode parseSingleDocument(String json) {
		try (JsonParser parser = this.mapper.tokenStreamFactory()
				.createParser(json.getBytes(StandardCharsets.UTF_8))) {
			if (parser.nextToken() == null) {
				return null;
			}
			JsonNode root = this.mapper.readTree(parser);
			return parser.nextToken() == null ? root : null;
		}
		catch (JacksonException exception) {
			return null;
		}
	}

	private static SourceContextExtractionResult rejected(String reasonCode) {
		return new SourceContextExtractionResult(
				outcome(ContextExtractionStatus.INVALID_OUTPUT, reasonCode),
				ContextExtractionCounts.empty(), null, null);
	}

	private static ContextExtractionOutcome outcome(
			ContextExtractionStatus status, String reasonCode) {
		return new ContextExtractionOutcome(status, reasonCode, false, List.of());
	}

	private record Validation<T>(T value, int mismatches, boolean statusMismatch, Reason reason) {
		private Validation(T value, int mismatches, boolean statusMismatch) {
			this(value, mismatches, statusMismatch, mismatches > 0 ? Reason.EVIDENCE_NOT_FOUND : Reason.NONE);
		}
		private static <T> Validation<T> mismatch(T value, Reason reason) {
			return new Validation<>(value, 1, false, reason);
		}

		private static <T> Validation<T> valid(T value) {
			return new Validation<>(value, 0, false);
		}

		private static <T> Validation<T> mismatch(T value) {
			return new Validation<>(value, 1, false);
		}
	}

	private record ValidatedItem<T>(T value, int offset) {
	}

	private record LocatedText(String text, CaptionEvidenceRef ref) {
	}

	private record ModelOutput(
			ModelCollectionContext collectionContext,
			ModelSourcePresentation sourcePresentation,
			List<ModelSharedClaim> sharedPlaceClaims,
			List<ModelPlace> places, List<tools.jackson.databind.JsonNode> nonCandidateMentions) {
	}

	private record ModelCollectionContext(
			ModelField collectionRegionText, ModelCount declaredPlaceCount) {
	}

	private record ModelSourcePresentation(
			SourceContextSnapshot.SourcePresentationStatus status,
			ModelTitle title,
			List<ModelTag> tags) {
	}

	private record ModelTitle(String value, List<String> evidenceQuotes) {
	}

	private record ModelTag(
			SourceContextSnapshot.TagType type, String text, String evidenceQuote) {
	}

	private record ModelSharedClaim(
			SourceContextSnapshot.SharedAttributeType attributeType,
			String text,
			String evidenceQuote) {
	}

	private record ModelPlace(
			ModelField placeName,
			ModelField branchHint,
			ModelField regionHint,
			ModelField addressHint,
			ModelField contextHint,
			ModelAttribution attribution,
			ModelSummary summary,
			List<ModelTextItem> keywords,
			List<ModelMentionedItem> mentionedItems,
			List<ModelTextItem> businessHours, String entryEvidenceQuote) {
	}

	private record ModelAttribution(
			SourceContextSnapshot.PlaceContextStatus status,
			List<String> ambiguousEvidenceQuotes) {
	}

	private record ModelSummary(String value, List<String> evidenceQuotes) {
	}

	private record ModelTextItem(String text, String evidenceQuote) {
	}

	private record ModelMentionedItem(
			SourceContextSnapshot.MentionedItemType type,
			String text,
			String evidenceQuote) {
	}

	private record ModelField(String value, String evidenceQuote) {
	}

	private record ModelCount(BigInteger value, String evidenceQuote) {
	}
}
