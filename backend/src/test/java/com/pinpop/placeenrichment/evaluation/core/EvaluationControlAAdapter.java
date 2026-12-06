package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes;
import com.pinpop.placeenrichment.domain.research.ResearchFact;

/** Projects an already-produced production A result; it never calls or changes production A. */
public final class EvaluationControlAAdapter {

	public Projection project(PlaceResearchTypes.Result result) {
		List<ResearchFact> sourceFacts = new ArrayList<>();
		sourceFacts.addAll(result.general().facts());
		sourceFacts.addAll(result.businessHours().facts());
		List<CandidateFact> facts = new ArrayList<>();
		java.util.Set<String> returnedSources = new java.util.LinkedHashSet<>();
		int ordinal = 1;
		for (ResearchFact source : sourceFacts) {
			List<EvidenceLocator> evidence = source.citations().stream()
					.map(citation -> {
						String sourceId = sourceId(citation.sourceUrl());
						returnedSources.add(sourceId);
						return new EvidenceLocator(sourceId, null);
					})
					.toList();
			facts.add(new CandidateFact("fact-" + ordinal++, field(source.value()),
					value(source.value()), evidence));
		}
		boolean failed = result.general().status() == PlaceResearchTypes.StageStatus.FAILED
				|| result.businessHours().status() == PlaceResearchTypes.StageStatus.FAILED;
		boolean degraded = failed
				|| result.general().status() == PlaceResearchTypes.StageStatus.CONFLICTED
				|| result.businessHours().status() == PlaceResearchTypes.StageStatus.CONFLICTED
				|| result.general().validSubsetOnly()
				|| result.businessHours().validSubsetOnly()
				|| result.general().candidateCapDropped()
				|| result.businessHours().candidateCapDropped();
		CandidateOutcome outcome = facts.isEmpty()
				? failed ? CandidateOutcome.PROVIDER_FAILURE
						: degraded ? CandidateOutcome.PARTIAL : CandidateOutcome.NO_FACTS
				: degraded ? CandidateOutcome.PARTIAL : CandidateOutcome.SUCCESS;
		return new Projection(new Candidate(Arm.A, outcome, facts, 0), returnedSources);
	}

	public static String sourceId(String canonicalUrl) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(canonicalUrl.getBytes(StandardCharsets.UTF_8));
			return "research-" + HexFormat.of().formatHex(digest, 0, 12);
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static String value(ResearchFact.Value value) {
		return switch (value) {
			case ResearchFact.SignatureFeature feature -> feature.label() + " ("
					+ words(feature.predicate().name()) + ")";
			case ResearchFact.RepresentativeMenu menu -> menu.name();
			case ResearchFact.Parking parking -> "Parking "
					+ words(parking.availability().name());
			case ResearchFact.PriceRange price -> price(price);
			case ResearchFact.BusinessHours hours -> hours(hours);
		};
	}

	private static String price(ResearchFact.PriceRange value) {
		String amount;
		if (value.minimumKrw() != null && value.maximumKrw() != null
				&& value.minimumKrw().equals(value.maximumKrw())) {
			amount = "KRW " + value.minimumKrw();
		}
		else if (value.minimumKrw() != null && value.maximumKrw() != null) {
			amount = "KRW " + value.minimumKrw() + "-" + value.maximumKrw();
		}
		else if (value.minimumKrw() != null) {
			amount = "KRW " + value.minimumKrw() + " or more";
		}
		else {
			amount = "up to KRW " + value.maximumKrw();
		}
		String subject = value.subject() == null ? "Price" : value.subject();
		return value.basis() == ResearchFact.PriceBasis.UNKNOWN
				? subject + ": " + amount
				: subject + ": " + amount + " (" + words(value.basis().name()) + ")";
	}

	private static String hours(ResearchFact.BusinessHours value) {
		StringJoiner result = new StringJoiner("; ");
		result.add(value.timeZone());
		value.days().forEach(day -> result.add(day.day().name() + " "
				+ schedule(day.status(), day.openIntervals(), day.breakIntervals())));
		value.exceptions().forEach(exception -> result.add(
				"Exception " + words(exception.kind().name()) + " " + exception.label() + " "
						+ schedule(exception.status(), exception.openIntervals(),
								exception.breakIntervals())));
		return result.toString();
	}

	private static String schedule(ResearchFact.HoursStatus status,
			List<ResearchFact.Interval> opens, List<ResearchFact.Interval> breaks) {
		if (status != ResearchFact.HoursStatus.OPEN) {
			return words(status.name());
		}
		String openText = intervals(opens);
		return breaks.isEmpty() ? "open " + openText
				: "open " + openText + ", breaks " + intervals(breaks);
	}

	private static String intervals(List<ResearchFact.Interval> values) {
		return values.stream().map(value -> value.start() + "-" + value.end()
				+ (value.endsNextDay() ? " next day" : ""))
				.collect(java.util.stream.Collectors.joining(", "));
	}

	private static String words(String value) {
		return value.toLowerCase(Locale.ROOT).replace('_', ' ');
	}

	private static Field field(ResearchFact.Value value) {
		return switch (value) {
			case ResearchFact.SignatureFeature ignored -> Field.FEATURE_REVIEW;
			case ResearchFact.RepresentativeMenu ignored -> Field.MENU;
			case ResearchFact.PriceRange ignored -> Field.PRICE;
			case ResearchFact.Parking ignored -> Field.PARKING;
			case ResearchFact.BusinessHours ignored -> Field.BUSINESS_HOURS;
		};
	}

	public record Projection(Candidate candidate, java.util.Set<String> returnedSourceIds) {
		public Projection {
			java.util.Objects.requireNonNull(candidate, "candidate");
			returnedSourceIds = java.util.Set.copyOf(returnedSourceIds);
		}
	}
}
