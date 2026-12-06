package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.text.Normalizer;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.ConflictAlternative;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.ConflictClaim;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.OfficialClaim;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.Search10Output;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.TargetProfile;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.AcquisitionBatch;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.EvidenceLayer;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.EvidenceLayerKind;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.SourceAcquisition;

/** Request-local Search10 policy. Semantic conflicts and operator attribution remain model claims. */
public final class Search10CandidatePolicy {
	public static final String VERSION = "search10-conflict-priority-policy.v1";
	private static final Pattern BUSINESS_NUMBER = Pattern.compile(
			"(?:사업자\\s*(?:등록)?\\s*번호|사업자등록증)\\s*[:：-]?\\s*\\d{3}[-\\s]?\\d{2}[-\\s]?\\d{5}");
	private static final Pattern UNNAMED_PRICE = Pattern.compile(
			"(?iu)\\s*(?:현재\\s*)?(?:가격\\s*)?(?:₩|\\$)?\\s*\\d[\\d,.]*\\s*(?:원|krw|usd)?\\s*");
	private static final Pattern PRICE_AMOUNT = Pattern.compile(
			"(?iu)(?:₩|\\$)?\\s*\\d[\\d,.]*\\s*(?:원|krw|usd)");
	private static final Pattern NUMBER = Pattern.compile("\\d+(?:,\\d+)*(?:\\.\\d+)?");
	private static final Pattern PARKING_CLAUSE_SEPARATOR = Pattern.compile(
			"(?<!\\p{Nd})[,，]|[,，](?!\\p{Nd})|[;；\\r\\n]+");
	private static final Pattern PARKING_UNSUPPORTED_JOIN = Pattern.compile(
			"\\s(?:및|그리고|또는|혹은)\\s|[·/&]");

	public Assessment assess(TargetProfile target, AcquisitionBatch acquisitions,
			Search10Output output, MechanicalValidation validation) {
		Objects.requireNonNull(target);
		Objects.requireNonNull(acquisitions);
		Objects.requireNonNull(output);
		Objects.requireNonNull(validation);
		Map<String, SourceAcquisition> eligible = new LinkedHashMap<>();
		for (SourceAcquisition source : acquisitions.sources())
			if (source.evidence() != null
					&& Search10ExtractContract.effectiveBranchRelation(target, source)
							.targetFactEligible())
				eligible.put(source.source().document().sourceId(), source);

		Map<String, OfficialClaim> official = new LinkedHashMap<>();
		for (OfficialClaim claim : output.officialClaims()) {
			SourceAcquisition source = eligible.get(claim.sourceId());
			if (source != null && source.outcome()
					== Search10EvaluationContract.SourceAcquisitionOutcome.EXTRACT_USABLE) {
				for (EvidenceLayer layer : source.evidence().layers()) {
					if (layer.kind() == EvidenceLayerKind.EXTRACT
							&& layer.containsQuote(claim.operatorQuote())
							&& layer.containsQuote(claim.businessRegistrationQuote())
							&& Search10EvaluationContract.sourceMentionsTarget(target,
									source.source(), claim.operatorQuote())
							&& BUSINESS_NUMBER.matcher(claim.businessRegistrationQuote()).find())
						official.putIfAbsent(claim.sourceId(), claim);
				}
			}
		}

		List<CandidateFact> facts = new ArrayList<>(validation.candidate().facts());
		List<ConflictDecision> conflicts = new ArrayList<>();
		for (ConflictClaim claim : coalescedConflicts(output.conflicts())) {
			if (!validAlternatives(claim, eligible, target)) {
				conflicts.add(new ConflictDecision(claim, ConflictStatus.INVALID_EVIDENCE,
						null, "invalid_conflict_evidence", null));
				continue;
			}
			ConflictDecision decision = choose(claim, eligible, official, target.target().observedAt());
			if (decision.status().resolved()) {
				CandidateOutcome outcome = validation.candidate().outcome();
				if (outcome != CandidateOutcome.SUCCESS && outcome != CandidateOutcome.PARTIAL
						&& outcome != CandidateOutcome.NO_FACTS) {
					decision = new ConflictDecision(claim, ConflictStatus.UNRESOLVED, null,
							"candidate_not_usable", null);
				}
				else {
					String failure = claim.field() == Field.PARKING
							? replaceParkingFacts(facts, claim, decision.selectedAlternative())
							: replaceFact(facts, claim, decision.selectedAlternative())
									? null : "candidate_fact_cap";
					if (failure != null)
						decision = new ConflictDecision(claim, ConflictStatus.UNRESOLVED,
								null, failure, null);
				}
			}
			conflicts.add(decision);
		}

		List<CandidateFact> curatedFacts = new ArrayList<>();
		Set<String> menuNames = new HashSet<>();
		int duplicateMenus = 0;
		int cappedMenus = 0;
		int retainedMenus = 0;
		for (CandidateFact fact : facts) {
			if (fact.field() == Field.MENU) {
				if (!menuNames.add(normalize(fact.value()))) {
					duplicateMenus++;
					continue;
				}
				if (retainedMenus == 3) {
					cappedMenus++;
					continue;
				}
				retainedMenus++;
			}
			curatedFacts.add(fact);
		}
		Candidate sourceCandidate = validation.candidate();
		CandidateOutcome outcome = sourceCandidate.outcome();
		if (curatedFacts.isEmpty() && outcome == CandidateOutcome.SUCCESS) outcome = CandidateOutcome.NO_FACTS;
		if (!curatedFacts.isEmpty() && outcome == CandidateOutcome.NO_FACTS) outcome = CandidateOutcome.SUCCESS;
		MechanicalValidation curated = new MechanicalValidation(new Candidate(
				sourceCandidate.arm(), outcome, curatedFacts, sourceCandidate.modelCalls()),
				validation.rejections());
		for (int i = 0; i < conflicts.size(); i++) {
			ConflictDecision decision = conflicts.get(i);
			if (decision.status().resolved() && curatedFacts.stream().noneMatch(fact ->
					fact.field() == decision.claim().field()
							&& fact.value().equals(selectedValue(decision.claim(), decision.selectedAlternative()))
							&& fact.evidence().contains(decision.selectedAlternative().evidence())))
				conflicts.set(i, new ConflictDecision(decision.claim(), ConflictStatus.UNRESOLVED,
						null, "selected_value_not_retained", null));
		}

		return new Assessment(curated, conflicts, List.copyOf(official.values()),
				duplicateMenus, cappedMenus);
	}

	/** Filter whole tiers, rather than using a non-transitive pairwise missing-date comparator. */
	private static ConflictDecision choose(ConflictClaim claim,
			Map<String, SourceAcquisition> sources, Map<String, OfficialClaim> official,
			Instant observedAt) {
		List<ConflictAlternative> remaining = new ArrayList<>(claim.alternatives());
		boolean equivalent = remaining.stream().map(value -> equivalentValue(claim.field(), value.value()))
				.distinct().count() == 1;
		ConflictStatus basis = ConflictStatus.PROVIDER_ORDER_PRIORITY;
		List<ConflictAlternative> operator = remaining.stream().filter(value ->
				official.containsKey(value.evidence().sourceId())
						&& quotedInExtract(sources.get(value.evidence().sourceId()), value.evidence().quote()))
				.toList();
		if (!operator.isEmpty()) {
			remaining = new ArrayList<>(operator);
			if (operator.size() < claim.alternatives().size()) basis = ConflictStatus.OFFICIAL_PRIORITY;
		}
		if (remaining.stream().allMatch(value -> published(sources.get(value.evidence().sourceId()), observedAt) != null)) {
			LocalDate latest = remaining.stream().map(value -> published(sources.get(value.evidence().sourceId()), observedAt))
					.max(LocalDate::compareTo).orElseThrow();
			int before = remaining.size();
			remaining.removeIf(value -> !latest.equals(published(sources.get(value.evidence().sourceId()), observedAt)));
			if (before > remaining.size() && basis != ConflictStatus.OFFICIAL_PRIORITY)
				basis = ConflictStatus.LATEST_PRIORITY;
		}
		BigDecimal highestScore = remaining.stream().map(value -> sources.get(value.evidence().sourceId())
				.source().document().relevanceScore()).filter(Objects::nonNull)
				.max(BigDecimal::compareTo).orElse(null);
		if (highestScore != null) {
			int before = remaining.size();
			remaining.removeIf(value -> {
				BigDecimal score = sources.get(value.evidence().sourceId()).source().document().relevanceScore();
				return score == null || score.compareTo(highestScore) != 0;
			});
			if (before > remaining.size() && basis == ConflictStatus.PROVIDER_ORDER_PRIORITY)
				basis = ConflictStatus.SCORE_PRIORITY;
		}
		ConflictAlternative selected = remaining.stream().min(java.util.Comparator.comparingInt(value ->
				sources.get(value.evidence().sourceId()).source().document().providerOrder())).orElseThrow();
		String sourceId = selected.evidence().sourceId();
		if (claim.alternatives().stream().filter(value -> sourceId.equals(value.evidence().sourceId()))
				.map(value -> equivalentValue(claim.field(), value.value())).distinct().count() > 1)
			return new ConflictDecision(claim, ConflictStatus.UNRESOLVED, null,
					"priority_source_internally_conflicted", null);
		return new ConflictDecision(claim, equivalent ? ConflictStatus.EQUIVALENT : basis,
				sourceId, equivalent ? "equivalent_values_not_conflict" : basis.name().toLowerCase(Locale.ROOT), selected);
	}

	private static boolean replaceFact(List<CandidateFact> facts, ConflictClaim claim,
			ConflictAlternative selected) {
		if (bytes(selectedValue(claim, selected)) > 4_096) return false;
		int first = -1;
		String id = null;
		for (int i = 0; i < facts.size(); i++) {
			CandidateFact fact = facts.get(i);
			boolean matching = fact.field() == claim.field() && switch (claim.field()) {
				case BUSINESS_HOURS -> true; // Adopt a whole schedule, never splice sources.
				case PARKING -> throw new IllegalStateException("parking requires atomic clause replacement");
				case PRICE -> claim.alternatives().stream().anyMatch(value ->
						evidenceOverlapsAlternative(fact, value) && priceItemMatches(fact, claim, value));
				case MENU -> normalize(fact.value()).equals(normalize(selected.value()))
						|| claim.alternatives().stream().anyMatch(value ->
								evidenceOverlapsAlternative(fact, value)
										&& normalize(fact.value()).equals(normalize(value.value())));
				default -> containsSubject(fact.value(), claim.subject())
						|| claim.alternatives().stream().anyMatch(value -> matchesAlternativeValue(fact, value));
			};
			if (!matching) continue;
			if (first < 0) { first = i; id = fact.factId(); }
			facts.remove(i--);
		}
		if (first < 0) {
			if (facts.size() == CANDIDATE_FACT_CAP) return false;
			first = facts.size();
			int suffix = 0;
			Set<String> ids = new HashSet<>();
			for (CandidateFact fact : facts) ids.add(fact.factId());
			do { id = "priority-" + suffix++; } while (ids.contains(id));
		}
		facts.add(first, new CandidateFact(id, claim.field(), selectedValue(claim, selected),
				List.of(selected.evidence())));
		return true;
	}

	/** Only literal, explicitly separated clauses are spliced; ambiguous prose stays unresolved. */
	private static String replaceParkingFacts(List<CandidateFact> facts, ConflictClaim claim,
			ConflictAlternative selected) {
		if (bytes(selected.value()) > 4_096) return "candidate_fact_cap";
		if (PARKING_UNSUPPORTED_JOIN.matcher(selected.value()).find()) return "parking_clause_ambiguous";
		if (claim.alternatives().stream().anyMatch(value -> normalize(value.value()).isEmpty()))
			return "parking_clause_ambiguous";
		List<CandidateFact> replacement = new ArrayList<>();
		int first = -1;
		String reusableId = null;
		for (CandidateFact fact : facts) {
			List<ConflictAlternative> related = fact.field() == Field.PARKING
					? claim.alternatives().stream().filter(value -> evidenceOverlapsAlternative(fact, value)).toList()
					: List.of();
			if (related.isEmpty()) {
				if (fact.field() == Field.PARKING && parkingClauses(fact.value()).stream()
						.anyMatch(clause -> claim.alternatives().stream().anyMatch(value ->
								parkingValueOverlapsAlternative(clause, value))))
					return "parking_clause_ambiguous";
				replacement.add(fact);
				continue;
			}
			if (PARKING_UNSUPPORTED_JOIN.matcher(fact.value()).find()) return "parking_clause_ambiguous";
			if (related.stream().anyMatch(value -> equivalentValue(Field.PARKING, fact.value())
					.equals(equivalentValue(Field.PARKING, value.value())))) {
				// Whole compound alternatives do not identify each changed clause or its retained evidence.
				if (parkingClauses(fact.value()).size() != 1 || parkingClauses(selected.value()).size() != 1)
					return "parking_clause_ambiguous";
				if (first < 0) first = replacement.size();
				if (reusableId == null) reusableId = fact.factId();
				continue;
			}
			List<String> retained = new ArrayList<>();
			boolean matched = false;
			for (String clause : parkingClauses(fact.value())) {
				if (normalize(clause).isEmpty()) return "parking_clause_ambiguous";
				if (related.stream().anyMatch(value -> equivalentValue(Field.PARKING, clause)
						.equals(equivalentValue(Field.PARKING, value.value())))) {
					matched = true;
				}
				else {
					boolean quoted = related.stream().anyMatch(value ->
							parkingClauses(value.evidence().quote()).stream().anyMatch(part ->
									equivalentValue(Field.PARKING, clause).equals(equivalentValue(Field.PARKING, part))))
							|| fact.evidence().stream().anyMatch(locator ->
									parkingClauses(locator.quote()).stream().anyMatch(part ->
											equivalentValue(Field.PARKING, clause).equals(equivalentValue(Field.PARKING, part))));
					boolean independent = quoted && claim.alternatives().stream().noneMatch(value ->
							parkingValueOverlapsAlternative(clause, value));
					if (!independent) return "parking_clause_ambiguous";
					retained.add(clause);
				}
			}
			if (!matched) {
				replacement.add(fact);
				continue;
			}
			if (first < 0) first = replacement.size();
			if (retained.isEmpty()) {
				if (reusableId == null) reusableId = fact.factId();
			}
			else {
				String value = String.join(", ", retained);
				if (bytes(value) > 4_096) return "candidate_fact_cap";
				replacement.add(new CandidateFact(fact.factId(), Field.PARKING, value, fact.evidence()));
			}
		}
		if (replacement.size() >= CANDIDATE_FACT_CAP) return "candidate_fact_cap";
		if (first < 0) first = replacement.size();
		if (reusableId == null) {
			Set<String> ids = new HashSet<>();
			for (CandidateFact fact : facts) ids.add(fact.factId());
			int suffix = 0;
			do { reusableId = "priority-" + suffix++; } while (ids.contains(reusableId));
		}
		replacement.add(first, new CandidateFact(reusableId, Field.PARKING, selected.value(),
				List.of(selected.evidence())));
		facts.clear();
		facts.addAll(replacement);
		return null;
	}

	private static List<String> parkingClauses(String text) {
		return java.util.Arrays.stream(PARKING_CLAUSE_SEPARATOR.split(text))
				.map(String::strip).filter(value -> !value.isEmpty()).toList();
	}

	private static boolean parkingValueOverlapsAlternative(String clause, ConflictAlternative alternative) {
		String candidate = equivalentValue(Field.PARKING, clause);
		String value = equivalentValue(Field.PARKING, alternative.value());
		return candidate.isEmpty() || value.isEmpty()
				|| containsValueToken(candidate, value) || containsValueToken(value, candidate);
	}

	/** Compare literal item labels, not a dish-name substring that also matches other sizes. */
	private static boolean priceItemMatches(CandidateFact fact, ConflictClaim claim,
			ConflictAlternative alternative) {
		if (UNNAMED_PRICE.matcher(fact.value()).matches()) return true;
		String item = priceItemLabel(fact.value());
		return item != null && !item.isEmpty() && (item.equals(normalize(claim.subject()))
				|| item.equals(priceItemLabel(alternative.value()))
				|| item.equals(priceItemLabel(alternative.evidence().quote())));
	}

	private static String priceItemLabel(String value) {
		var amounts = PRICE_AMOUNT.matcher(value);
		if (!amounts.find()) return null;
		int start = amounts.start();
		int end = amounts.end();
		if (amounts.find()) return null; // A whole menu table is not one item label.
		return normalize((value.substring(0, start) + value.substring(end)).strip()
				.replaceFirst("(?:현재\\s*)?가격(?:은|이)?\\s*$", ""));
	}

	/** Numeric evidence only; semantic assertions still require the agent's raw review. */
	private static Set<BigDecimal> numbers(String value) {
		Set<BigDecimal> result = new HashSet<>();
		var matcher = NUMBER.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC));
		while (matcher.find())
			result.add(new BigDecimal(matcher.group().replace(",", "")).stripTrailingZeros());
		return result;
	}

	private static String selectedValue(ConflictClaim claim, ConflictAlternative value) {
		return claim.field() == Field.PRICE && !containsSubject(value.value(), claim.subject())
				? claim.subject() + " " + value.value() : value.value();
	}

	private static boolean containsSubject(String text, String subject) {
		return Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + Pattern.quote(subject.strip())
				+ "(?![\\p{L}\\p{N}])").matcher(text).find();
	}

	private static String equivalentValue(Field field, String value) {
		String normalized = normalize(value);
		return field == Field.PARKING && Set.of("주차없음", "주차불가능").contains(normalized)
				? "주차불가능" : normalized;
	}

	private static boolean quotedInExtract(SourceAcquisition source, String quote) {
		return source != null && source.evidence().layers().stream().anyMatch(layer ->
				layer.kind() == EvidenceLayerKind.EXTRACT && layer.containsQuote(quote));
	}

	private static List<ConflictClaim> coalescedConflicts(List<ConflictClaim> claims) {
		Map<String, ConflictClaim> bySubject = new LinkedHashMap<>();
		for (ConflictClaim claim : claims) {
			String key = claim.field() + "\u0000" + normalize(claim.subject());
			ConflictClaim previous = bySubject.get(key);
			if (previous == null) {
				bySubject.put(key, claim);
				continue;
			}
			List<ConflictAlternative> alternatives = new ArrayList<>(previous.alternatives());
			Set<String> exact = new HashSet<>();
			for (ConflictAlternative alternative : alternatives)
				exact.add(alternativeKey(alternative));
			for (ConflictAlternative alternative : claim.alternatives())
				if (exact.add(alternativeKey(alternative))) alternatives.add(alternative);
			bySubject.put(key, new ConflictClaim(previous.field(), previous.subject(),
					alternatives));
		}
		return List.copyOf(bySubject.values());
	}

	private static String alternativeKey(ConflictAlternative alternative) {
		return alternative.evidence().sourceId() + "\u0000" + normalize(alternative.value())
				+ "\u0000" + alternative.evidence().quote();
	}

	private static boolean matchesAlternativeValue(CandidateFact fact,
			ConflictAlternative alternative) {
		String value = normalize(alternative.value());
		if (value.isEmpty()) return false;
		String candidate = normalize(fact.value());
		return containsValueToken(candidate, value)
				&& evidenceOverlapsAlternative(fact, alternative);
	}

	private static boolean evidenceOverlapsAlternative(CandidateFact fact,
			ConflictAlternative alternative) {
		if (alternative.evidence().quote() == null) return false;
		String expected = normalize(alternative.evidence().quote());
		if (expected.isEmpty()) return false;
		return fact.evidence().stream().anyMatch(locator -> {
			if (!locator.sourceId().equals(alternative.evidence().sourceId())
					|| locator.quote() == null) return false;
			String actual = normalize(locator.quote());
			return !actual.isEmpty() && (containsValueToken(actual, expected)
					|| containsValueToken(expected, actual));
		});
	}

	private static boolean containsValueToken(String candidate, String value) {
		for (int at = candidate.indexOf(value); at >= 0;
				at = candidate.indexOf(value, at + 1)) {
			int end = at + value.length();
			boolean numericPrefix = Character.isDigit(value.charAt(0));
			boolean numericSuffix = Character.isDigit(value.charAt(value.length() - 1));
			if ((!numericPrefix || at == 0 || !Character.isDigit(candidate.charAt(at - 1)))
					&& (!numericSuffix || end == candidate.length()
							|| !Character.isDigit(candidate.charAt(end)))) return true;
		}
		return false;
	}

	private static boolean validAlternatives(ConflictClaim claim,
			Map<String, SourceAcquisition> eligible, TargetProfile target) {
		if (claim.subject() == null || claim.subject().isBlank()
				|| claim.alternatives().size() < 2) return false;
		Set<String> values = new HashSet<>();
		Set<String> observedBranches = new HashSet<>();
		int unspecifiedBranches = 0;
		for (ConflictAlternative alternative : claim.alternatives()) {
			SourceAcquisition source = eligible.get(alternative.evidence().sourceId());
			if (source == null || alternative.value() == null || alternative.value().isBlank()
					|| !source.evidence().containsQuote(alternative.evidence().quote())) return false;
			if (claim.field() == Field.PRICE && !numbers(alternative.evidence().quote())
					.containsAll(numbers(alternative.value()))) return false;
			String branch = Search10ExtractContract.observedBranch(target, source);
			if (Search10ExtractContract.effectiveBranchRelation(target, source) == Search10EvaluationContract.BranchRelation.SAME_ADDRESS)
				branch = target.branchName();
			if (branch == null) unspecifiedBranches++;
			else observedBranches.add(Search10EvaluationContract.normalizeBranch(branch));
			values.add(normalize(alternative.value()));
		}
		return !values.isEmpty() && observedBranches.size() <= 1;
	}

	private static LocalDate published(SourceAcquisition source, Instant observedAt) {
		if (source == null) return null;
		String date = source.source().document().publishedDate();
		if (date == null) return null;
		LocalDate parsed;
		try { parsed = LocalDate.parse(date); }
		catch (DateTimeParseException invalidDate) {
			Instant instant;
			try { instant = OffsetDateTime.parse(date).toInstant(); }
			catch (DateTimeParseException invalidIso) {
				try { instant = ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant(); }
				catch (DateTimeParseException invalidRfc) {
					try {
						if (!date.matches("\\d{10}|\\d{13}")) return null;
						long epoch = Long.parseLong(date);
						instant = date.length() == 13 ? Instant.ofEpochMilli(epoch) : Instant.ofEpochSecond(epoch);
					}
					catch (RuntimeException invalidEpoch) { return null; }
				}
			}
			if (instant.isAfter(observedAt)) return null;
			parsed = instant.atOffset(ZoneOffset.UTC).toLocalDate();
		}
		return parsed.isAfter(observedAt.atOffset(ZoneOffset.UTC).toLocalDate()) ? null : parsed;
	}

	private static String normalize(String value) {
		return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
				.replaceAll("[^\\p{L}\\p{N}]", "");
	}

	public enum ConflictStatus {
		OFFICIAL_PRIORITY, LATEST_PRIORITY, SCORE_PRIORITY, PROVIDER_ORDER_PRIORITY, EQUIVALENT,
		UNRESOLVED, INVALID_EVIDENCE;
		public boolean resolved() { return this != UNRESOLVED && this != INVALID_EVIDENCE; }
	}

	public record ConflictDecision(ConflictClaim claim, ConflictStatus status,
			String prioritySourceId, String reason, ConflictAlternative selectedAlternative) {
		public String selectedValue() {
			return selectedAlternative == null ? null : Search10CandidatePolicy.selectedValue(claim, selectedAlternative);
		}
		@Override public String toString() {
			return "ConflictDecision[status=" + status + ", details=<redacted>]";
		}
	}

	public record Assessment(MechanicalValidation validation, List<ConflictDecision> conflicts,
			List<OfficialClaim> verifiedOfficialSources, int duplicateMenusRemoved, int menusCapped) {
		public Assessment {
			conflicts = List.copyOf(conflicts);
			verifiedOfficialSources = List.copyOf(verifiedOfficialSources);
		}
		public int verifiedOfficialSourceCount() { return verifiedOfficialSources.size(); }
		public long actualConflictCount() { return conflicts.stream()
				.filter(value -> value.status() != ConflictStatus.INVALID_EVIDENCE
						&& value.status() != ConflictStatus.EQUIVALENT).count(); }
		public long resolvedCount(ConflictStatus status) { return conflicts.stream()
				.filter(value -> value.status() == status).count(); }
		public long officialPriorityCount() { return conflicts.stream()
				.filter(value -> value.status() == ConflictStatus.OFFICIAL_PRIORITY).count(); }
		public long unresolvedConflictCount() { return conflicts.stream()
				.filter(value -> !value.status().resolved()).count(); }
		public long validUnresolvedConflictCount() { return conflicts.stream()
				.filter(value -> value.status() == ConflictStatus.UNRESOLVED).count(); }
		public long invalidEvidenceConflictCount() { return conflicts.stream()
				.filter(value -> value.status() == ConflictStatus.INVALID_EVIDENCE).count(); }
		public boolean unresolved() { return unresolvedConflictCount() > 0; }
	}
}
