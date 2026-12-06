package com.pinpop.placeresolution.infrastructure.context;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import com.pinpop.placeresolution.domain.context.SourceCaptionOwnershipV2;

import com.pinpop.placeresolution.application.port.out.context.ContextContract;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionOutcome;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes;
import com.pinpop.placeresolution.application.port.out.context.Evidence;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.EvidenceOffsets;
import com.pinpop.placeresolution.application.port.out.context.PlaceContext;

/**
 * V2 adapter for source-owned exact value spans and stable repeated-place assignment.
 */
final class SourceIdentityMapperV3 {

	IdentityResult validate(List<IdentityInput> rawPlaces, String caption) {
		List<NameProposal> proposals = new ArrayList<>(rawPlaces.size());
		int mismatches = 0;
		boolean anyNameDeclared = false;
		for (int rawIndex = 0; rawIndex < rawPlaces.size(); rawIndex++) {
			IdentityInput raw = rawPlaces.get(rawIndex);
			anyNameDeclared = anyNameDeclared || raw.placeName().value() != null;
			List<NameCandidate> candidates = locateNameCandidates(raw, caption);
            if (candidates.isEmpty() && rawPlaces.size() == 1) {
                candidates = recoverUniqueOwnedName(raw, caption);
            }
			if (candidates.isEmpty()) {
				if (raw.placeName().value() != null || raw.placeName().evidenceQuote() != null) {
					mismatches++;
				}
			}
			else {
				proposals.add(new NameProposal(rawIndex, raw, candidates));
			}
		}
		List<NamedPlace> named = assignNames(proposals, caption);
		mismatches += proposals.size() - named.size();
		if (named.isEmpty()) {
			ContextExtractionCounts counts = new ContextExtractionCounts(
					rawPlaces.size(), 0, 0, mismatches);
			return anyNameDeclared
					? new IdentityResult(
							outcome(ContextExtractionStatus.INVALID_OUTPUT,
									ContextReasonCodes.EVIDENCE_MISMATCH),
							List.of(), List.of(), List.of(), counts)
					: new IdentityResult(
							outcome(ContextExtractionStatus.NO_CANDIDATE,
									ContextReasonCodes.NO_SUPPORTED_PLACE),
							List.of(), List.of(), List.of(), counts);
		}

		named.sort(Comparator.comparingInt(NamedPlace::nameStart));
        var assignedOwnership = SourceCaptionOwnershipV2.layout(caption, named.stream()
                .map(p -> new SourceCaptionOwnershipV2.Range(p.nameStart(), p.nameEnd())).toList(),
                rawPlaces.size(), named.size(), 0);
        for (int i=0; i<named.size(); i++) {
            var p=named.get(i); var owner=assignedOwnership.nameWindow(i);
            var canonical = anchorCandidates(caption, p.raw(), p.name().value())
                    .stream().filter(owner::contains).findFirst().orElseThrow();
            if (canonical.startCodePoint()!=p.nameStart()) named.set(i,new NamedPlace(p.rawIndex(),p.raw(),
                    new ContextField(p.name().value(),new Evidence(EvidenceChannel.CAPTION,p.name().value(),
                            canonical.startCodePoint(),canonical.endCodePoint()),p.name().warningCodes()),
                    canonical.startCodePoint(),canonical.endCodePoint()));
        }
        named.sort(Comparator.comparingInt(NamedPlace::nameStart));
		List<ResolvedPlace> resolved = new ArrayList<>(named.size());
		int captionLength = EvidenceOffsets.codePointLength(caption);
		var ownership = SourceCaptionOwnershipV2.layout(caption, named.stream()
				.map(place -> new SourceCaptionOwnershipV2.Range(place.nameStart(), place.nameEnd())).toList(),
				rawPlaces.size(), named.size(), 0);
		for (int index = 0; index < named.size(); index++) {
			NamedPlace place = named.get(index);
			int nextStart = index == named.size() - 1
					? captionLength : named.get(index + 1).nameStart();
			ResolvedPlace placeWithHints = resolveHints(
					place,
					caption,
					nextStart, ownership, index);
			mismatches += placeWithHints.mismatchedHintCount();
			resolved.add(placeWithHints);
		}

		List<ResolvedPlace> distinct = withoutDuplicates(resolved);
		List<PlaceContext> places = new ArrayList<>(distinct.size());
		List<Integer> rawIndexes = new ArrayList<>(distinct.size());
		List<Integer> windowEnds = new ArrayList<>(distinct.size());
		for (int index = 0; index < distinct.size(); index++) {
			places.add(distinct.get(index).toPlaceContext("pc-" + (index + 1)));
			rawIndexes.add(distinct.get(index).rawIndex());
			windowEnds.add(distinct.get(index).windowEnd());
		}
		int duplicates = resolved.size() - distinct.size();
		ContextExtractionOutcome extractionOutcome;
		if (mismatches > 0) {
			extractionOutcome = outcome(
					ContextExtractionStatus.PARTIAL, ContextReasonCodes.EVIDENCE_MISMATCH);
		}
		else if (duplicates > 0) {
			extractionOutcome = outcome(
					ContextExtractionStatus.PARTIAL,
					ContextReasonCodes.DUPLICATE_PLACE_CONTEXT);
		}
		else {
			extractionOutcome = new ContextExtractionOutcome(
					ContextExtractionStatus.SUCCEEDED, null, false, List.of());
		}
		return new IdentityResult(
				extractionOutcome,
				places,
				rawIndexes,
				windowEnds,
				new ContextExtractionCounts(
						rawPlaces.size(), named.size(), duplicates, mismatches));
	}

	private static List<NamedPlace> assignNames(
			List<NameProposal> proposals, String caption) {
		if (proposals.isEmpty()) {
			return List.of();
		}
		List<CaptionBoundary> potentialBoundaries = potentialBoundaries(proposals);
		var ownership = SourceCaptionOwnershipV2.layout(caption, potentialBoundaries.stream()
				.map(boundary -> new SourceCaptionOwnershipV2.Range(boundary.start(), boundary.end())).toList(),
				proposals.size(), proposals.size(), 0,
                block -> proposals.stream().filter(proposal -> proposal.candidates().stream().anyMatch(candidate ->
                    block.contains(new SourceCaptionOwnershipV2.Range(candidate.nameStart(), candidate.nameEnd())))).count());
		List<RankedProposal> ranked = proposals.stream()
			.map(proposal -> rank(proposal, caption, potentialBoundaries, ownership))
			.sorted(Comparator.comparingInt(RankedProposal::bestMatches).reversed()
					.thenComparingInt(RankedProposal::bestCandidateCount)
					.thenComparing(Comparator.comparingInt(
							RankedProposal::declaredHintCount).reversed())
					.thenComparing(Comparator.comparingInt(
							RankedProposal::nameSpecificity).reversed())
					.thenComparing(RankedProposal::stableKey)
					.thenComparingInt(item -> item.proposal().rawIndex()))
			.toList();
		Set<Integer> consumedStarts = new HashSet<>();
		List<NamedPlace> assigned = new ArrayList<>(ranked.size());
		for (RankedProposal proposal : ranked) {
			CandidateScore selected = proposal.candidates().stream()
				.filter(candidate -> !consumedStarts.contains(candidate.candidate().nameStart()))
				.findFirst()
				.orElse(null);
			if (selected != null) {
				NameCandidate candidate = selected.candidate();
				consumedStarts.add(candidate.nameStart());
				assigned.add(new NamedPlace(
						proposal.proposal().rawIndex(),
						proposal.proposal().raw(),
						candidate.name(),
						candidate.nameStart(),
						candidate.nameEnd()));
			}
		}
		return assigned;
	}

	private static RankedProposal rank(
			NameProposal proposal,
			String caption,
			List<CaptionBoundary> boundaries, SourceCaptionOwnershipV2.Layout ownership) {
		boolean hasExplicitNameHeader = proposal.candidates().stream().anyMatch(candidate ->
				SourceCaptionOwnershipV2.nameAnchorRole(caption, new SourceCaptionOwnershipV2.Range(
						candidate.nameStart(), candidate.nameEnd())) == SourceCaptionOwnershipV2.NameAnchorRole.EXPLICIT_NAME_HEADER);
		List<CandidateScore> candidates = proposal.candidates().stream()
			.filter(candidate -> !hasExplicitNameHeader || SourceCaptionOwnershipV2.nameAnchorRole(caption,
					new SourceCaptionOwnershipV2.Range(candidate.nameStart(), candidate.nameEnd()))
					!= SourceCaptionOwnershipV2.NameAnchorRole.LOCATION_PIN_TOKEN)
			.map(candidate -> score(proposal.raw(), candidate, caption, boundaries, ownership))
			.sorted(Comparator.<CandidateScore>comparingInt(item -> SourceCaptionOwnershipV2.nameAnchorRole(caption,
						new SourceCaptionOwnershipV2.Range(item.candidate().nameStart(), item.candidate().nameEnd()))
						== SourceCaptionOwnershipV2.NameAnchorRole.EXPLICIT_NAME_HEADER ? 0 : 1)
					.thenComparing(Comparator.comparingInt(CandidateScore::matchedHintCount).reversed())
					.thenComparingInt(CandidateScore::mismatchedHintCount)
					.thenComparingInt(item -> item.candidate().nameStart()))
			.toList();
		int bestMatches = candidates.getFirst().matchedHintCount();
		int bestCandidateCount = (int) candidates.stream()
			.filter(candidate -> candidate.matchedHintCount() == bestMatches)
			.count();
		return new RankedProposal(
				proposal,
				candidates,
				bestMatches,
				bestCandidateCount,
				declaredHintCount(proposal.raw()),
				EvidenceOffsets.codePointLength(proposal.raw().placeName().value()),
				stableKey(proposal.raw()));
	}

	private static CandidateScore score(
			IdentityInput raw,
			NameCandidate candidate,
			String caption,
			List<CaptionBoundary> boundaries, SourceCaptionOwnershipV2.Layout ownership) {
		int boundaryIndex = 0;
		while (boundaries.get(boundaryIndex).start() != candidate.nameStart()) {
			boundaryIndex++;
		}
		int nextStart = boundaryIndex == boundaries.size() - 1
				? EvidenceOffsets.codePointLength(caption)
				: boundaries.get(boundaryIndex + 1).start();
		NamedPlace named = new NamedPlace(
				-1, raw, candidate.name(), candidate.nameStart(), candidate.nameEnd());
		ResolvedPlace resolved = resolveHints(
				named,
				caption,
				nextStart, ownership, boundaryIndex);
		return new CandidateScore(
				candidate, resolved.presentHintCount(), resolved.mismatchedHintCount());
	}

	private static List<CaptionBoundary> potentialBoundaries(List<NameProposal> proposals) {
		Map<Integer, Integer> byStart = new TreeMap<>();
		for (NameProposal proposal : proposals) {
			for (NameCandidate candidate : proposal.candidates()) {
				byStart.merge(candidate.nameStart(), candidate.nameEnd(), Math::max);
			}
		}
		return byStart.entrySet().stream()
			.map(entry -> new CaptionBoundary(entry.getKey(), entry.getValue()))
			.toList();
	}

	private static List<SourceCaptionOwnershipV2.Range> anchorCandidates(String caption, IdentityInput input, String quote) {
		String value = input.placeName().value();
		return input.addressOnly() && input.requireCompleteAddressNumbers()
				? SourceCaptionOwnershipV2.copiedAddressCandidates(caption, value, quote)
				: SourceCaptionOwnershipV2.copiedNameCandidates(caption, value, quote, input.incidentalNameScopes());
	}

	private static List<NameCandidate> locateNameCandidates(IdentityInput input, String caption) {
		FieldInput raw = input.placeName();
		var proved = anchorCandidates(caption, input, raw.evidenceQuote());
		if (proved.isEmpty()) return List.of();
		var all = anchorCandidates(caption, input, raw.value());
		var source = SourceCaptionOwnershipV2.layout(caption, all, 0, 0, 0);
		var owners = source.entries().stream().filter(owner -> proved.stream().anyMatch(owner::contains)).toList();
		return all.stream().filter(range -> proved.contains(range) || owners.stream().anyMatch(owner -> owner.contains(range)))
				.map(range -> new NameCandidate(new ContextField(raw.value(), new Evidence(
						EvidenceChannel.CAPTION, raw.value(), range.startCodePoint(), range.endCodePoint()),
						List.of()), range.startCodePoint(), range.endCodePoint())).toList();
	}


    /** Repair only a misselected quote; never infer a name or weaken exact source validation. */
    private static List<NameCandidate> recoverUniqueOwnedName(IdentityInput raw, String caption) {
        var name = raw.placeName();
        if (name.value() == null || name.evidenceQuote() == null
                || name.evidenceQuote().contains(name.value())) return List.of();
        var names = anchorCandidates(caption, raw, name.value());
        if (names.size() != 1) return List.of();
        var range = names.getFirst();
        int start = caption.offsetByCodePoints(0, range.startCodePoint());
        int lineStart = caption.lastIndexOf('\n', start - 1) + 1;
        int lineEnd = caption.indexOf('\n', start);
        if (lineEnd < 0) lineEnd = caption.length();
        if (!caption.substring(lineStart, lineEnd).strip().equals(name.value())
                && SourceCaptionOwnershipV2.nameAnchorRole(caption, range)
                    != SourceCaptionOwnershipV2.NameAnchorRole.EXPLICIT_NAME_HEADER) return List.of();
        var ownership = SourceCaptionOwnershipV2.layout(caption, names, 1, 1, 0);
        var owner = ownership.entry(0);
        if (owner == null) {
            if (!ownership.single()) return List.of();
            owner = new SourceCaptionOwnershipV2.Bounds(0, EvidenceOffsets.codePointLength(caption));
        }
        if (SourceCaptionOwnershipV2.copiedWithin(caption, name.evidenceQuote(), name.evidenceQuote(), owner) == null)
            return List.of();
        var address = raw.addressHint();
        if (!SourceCaptionOwnershipV2.addressShape(address.value())
                || addressWithin(address, caption, owner, raw.requireCompleteAddressNumbers()) == null)
            return List.of();
        return List.of(new NameCandidate(new ContextField(name.value(), new Evidence(
                EvidenceChannel.CAPTION, name.value(), range.startCodePoint(), range.endCodePoint()), List.of()),
                range.startCodePoint(), range.endCodePoint()));
    }

	private static int declaredHintCount(IdentityInput raw) {
		return declared(raw.branchHint()) + declared(raw.regionHint())
				+ declared(raw.addressHint()) + declared(raw.contextHint());
	}

	private static int declared(FieldInput value) {
		return value.value() == null && value.evidenceQuote() == null ? 0 : 1;
	}

	private static String stableKey(IdentityInput raw) {
		return List.of(raw.placeName(), raw.branchHint(), raw.regionHint(),
				raw.addressHint(), raw.contextHint()).stream()
			.map(field -> String.valueOf(field.value()))
			.collect(java.util.stream.Collectors.joining("\u0002"));
	}

	private static ResolvedPlace resolveHints(
			NamedPlace place, String caption,
			int windowEnd, SourceCaptionOwnershipV2.Layout ownership, int index) {
		IdentityInput raw = place.raw();
		ContextField branch = validateWithin(raw.branchHint(), caption,
				ownership.identityWindow(index, SourceCaptionOwnershipV2.HintKind.BRANCH));
		if (branch.isPresent() && !SourceCaptionOwnershipV2.validBranch(caption, branch.value(),
				new SourceCaptionOwnershipV2.Range(branch.evidence().startCodePoint(), branch.evidence().endCodePoint()),
				new SourceCaptionOwnershipV2.Range(place.nameStart(), place.nameEnd()))) branch = ContextField.mismatched();
		FieldInput rawAddress = raw.addressHint();
		ContextField address = fieldFromRange(rawAddress, addressWithin(rawAddress, caption,
				ownership.identityWindow(index, SourceCaptionOwnershipV2.HintKind.ADDRESS),
				raw.requireCompleteAddressNumbers()));
		if (address.isPresent() && !SourceCaptionOwnershipV2.addressShape(address.value())) address = ContextField.mismatched();
		if (address.isPresent()) address = withoutRepeatedBusinessSuffix(address, place.name());
		return new ResolvedPlace(place.rawIndex(), raw, place.name(), branch,
				validateWithin(raw.regionHint(), caption, ownership.identityWindow(index, SourceCaptionOwnershipV2.HintKind.REGION)),
				address,
				validateWithin(raw.contextHint(), caption, ownership.identityWindow(index, SourceCaptionOwnershipV2.HintKind.CONTEXT)),
				windowEnd);
	}

	private static ContextField withoutRepeatedBusinessSuffix(ContextField address, ContextField placeName) {
		String value = address.value();
		String name = placeName.value();
		int nameStart = value.lastIndexOf(name);
		if (nameStart <= 0 || !Character.isWhitespace(value.codePointBefore(nameStart))) {
			return address;
		}
		String suffix = value.substring(nameStart);
		if (!suffix.matches(Pattern.quote(name) + "(?:\\s*\\([^\\r\\n)]{1,64}\\))?")) {
			return address;
		}
		String trimmed = value.substring(0, nameStart).stripTrailing();
		if (!SourceCaptionOwnershipV2.addressShape(trimmed)) {
			return address;
		}
		int end = address.evidence().startCodePoint() + EvidenceOffsets.codePointLength(trimmed);
		return new ContextField(trimmed, new Evidence(EvidenceChannel.CAPTION, trimmed,
				address.evidence().startCodePoint(), end), List.of());
	}

	private static SourceCaptionOwnershipV2.Range addressWithin(FieldInput raw, String caption,
			SourceCaptionOwnershipV2.Bounds window, boolean requireCompleteAddressNumbers) {
		return requireCompleteAddressNumbers
				? SourceCaptionOwnershipV2.copiedAddressWithin(caption, raw.value(), raw.evidenceQuote(), window)
				: SourceCaptionOwnershipV2.copiedWithin(caption, raw.value(), raw.evidenceQuote(), window);
	}

	private static ContextField validateWithin(FieldInput raw, String caption, SourceCaptionOwnershipV2.Bounds window) {
		return fieldFromRange(raw, SourceCaptionOwnershipV2.copiedWithin(caption, raw.value(), raw.evidenceQuote(), window));
	}

	private static ContextField fieldFromRange(FieldInput raw, SourceCaptionOwnershipV2.Range ref) {
		if (raw.value() == null && raw.evidenceQuote() == null) return ContextField.absent();
		return ref == null ? ContextField.mismatched() : new ContextField(raw.value(), new Evidence(
				EvidenceChannel.CAPTION, raw.value(), ref.startCodePoint(), ref.endCodePoint()), List.of());
	}

	private static List<ResolvedPlace> withoutDuplicates(List<ResolvedPlace> values) {
		Set<String> seen = new LinkedHashSet<>();
		List<ResolvedPlace> distinct = new ArrayList<>(values.size());
		for (ResolvedPlace value : values) {
			if (seen.add(value.duplicateKey())) {
				distinct.add(value);
			}
		}
		return distinct;
	}

	private static ContextExtractionOutcome outcome(
			ContextExtractionStatus status, String reasonCode) {
		return new ContextExtractionOutcome(status, reasonCode, false, List.of());
	}

	record IdentityResult(
			ContextExtractionOutcome outcome,
			List<PlaceContext> places,
			List<Integer> rawIndexes,
			List<Integer> windowEnds,
			ContextExtractionCounts counts) {

		IdentityResult {
			places = List.copyOf(places);
			rawIndexes = List.copyOf(rawIndexes);
			windowEnds = List.copyOf(windowEnds);
			if (places.size() != rawIndexes.size() || places.size() != windowEnds.size()) {
				throw new IllegalArgumentException("identity bindings must stay aligned");
			}
		}
	}

	record IdentityInput(
			FieldInput placeName,
			FieldInput branchHint,
			FieldInput regionHint,
			FieldInput addressHint,
			FieldInput contextHint,
			boolean addressOnly,
			boolean requireCompleteAddressNumbers,
			List<SourceCaptionOwnershipV2.Bounds> incidentalNameScopes) {
	}

	record FieldInput(String value, String evidenceQuote) {
	}

	private record NameProposal(
			int rawIndex, IdentityInput raw, List<NameCandidate> candidates) {
	}

	private record NameCandidate(ContextField name, int nameStart, int nameEnd) {
	}

	private record RankedProposal(
			NameProposal proposal,
			List<CandidateScore> candidates,
			int bestMatches,
			int bestCandidateCount,
			int declaredHintCount,
			int nameSpecificity,
			String stableKey) {
	}

	private record CandidateScore(
			NameCandidate candidate, int matchedHintCount, int mismatchedHintCount) {
	}

	private record CaptionBoundary(int start, int end) {
	}

	private record NamedPlace(
			int rawIndex,
			IdentityInput raw,
			ContextField name,
			int nameStart,
			int nameEnd) {
	}

	private record ResolvedPlace(
			int rawIndex,
			IdentityInput sourceIdentity,
			ContextField placeName,
			ContextField branchHint,
			ContextField regionHint,
			ContextField addressHint,
			ContextField contextHint,
			int windowEnd) {

		private int mismatchedHintCount() {
			return mismatch(this.branchHint) + mismatch(this.regionHint)
					+ mismatch(this.addressHint) + mismatch(this.contextHint);
		}

		private int presentHintCount() {
			return present(this.branchHint) + present(this.regionHint)
					+ present(this.addressHint) + present(this.contextHint);
		}

		private String duplicateKey() {
			StringBuilder key = new StringBuilder();
			append(key, ContextContract.duplicateKeyPart(this.placeName.value()));
			append(key, keyPart(this.branchHint, this.sourceIdentity.branchHint()));
			append(key, keyPart(this.regionHint, this.sourceIdentity.regionHint()));
			append(key, keyPart(this.addressHint, this.sourceIdentity.addressHint()));
			return key.toString();
		}

		private PlaceContext toPlaceContext(String id) {
			return new PlaceContext(
					id,
					this.placeName,
					this.branchHint,
					this.regionHint,
					this.addressHint,
					this.contextHint);
		}

		private static void append(StringBuilder key, String value) {
			key.append(value.length()).append(':').append(value);
		}

		private static String keyPart(ContextField field, FieldInput source) {
			// A rejected hint cannot erase a distinct source identity before deduplication.
			String value = field.isPresent() ? field.value() : source.value();
			return value == null ? "" : ContextContract.duplicateKeyPart(value);
		}

		private static int mismatch(ContextField field) {
			return field.hasMismatch() ? 1 : 0;
		}

		private static int present(ContextField field) {
			return field.isPresent() ? 1 : 0;
		}
	}
}
