package com.pinpop.placeenrichment.domain.summary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Parking;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceRange;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RepresentativeMenu;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SignatureFeature;
import com.pinpop.placeenrichment.domain.research.SourceObservation;

/** Exact deterministic Korean templates and ordering for summary policy v1. */
public final class PlaceEnrichmentSummaryPolicy implements PlaceEnrichmentSummaryComposer {

	public static final String SIGNATURE_TEMPLATE = "place-summary.signature-features/v1";

	public static final String MENU_TEMPLATE = "place-summary.representative-menu/v1";

	public static final String PARKING_TEMPLATE = "place-summary.parking/v1";

	public static final String PRICE_TEMPLATE = "place-summary.price-range/v1";

	private static final List<FactType> ORDER = List.of(
			FactType.SIGNATURE_FEATURE,
			FactType.REPRESENTATIVE_MENU,
			FactType.PARKING,
			FactType.PRICE_RANGE);

	@Override
	public List<RenderedItem> render(List<FactInput> facts) {
		List<FactInput> inputs = List.copyOf(facts);
		if (inputs.stream().anyMatch(input -> input.type() == FactType.BUSINESS_HOURS)) {
			inputs = inputs.stream().filter(input -> input.type() != FactType.BUSINESS_HOURS)
					.toList();
		}
		List<RenderedItem> result = new ArrayList<>();
		for (FactType type : ORDER) {
			List<FactInput> bucket = inputs.stream().filter(input -> input.type() == type)
					.sorted(Comparator.comparingInt(FactInput::ordinal)).toList();
			if (type == FactType.SIGNATURE_FEATURE) {
				for (int index = 0; index < bucket.size(); index += 3) {
					result.add(signatures(bucket.subList(index, Math.min(index + 3, bucket.size()))));
				}
			}
			else {
				bucket.forEach(input -> result.add(atomic(input)));
			}
		}
		if (result.size() > 15) {
			throw new UnsupportedSummary();
		}
		return List.copyOf(result);
	}

	private static RenderedItem signatures(List<FactInput> inputs) {
		List<SignatureFeature> values = inputs.stream().map(input -> {
			if (!(input.value() instanceof SignatureFeature value)) {
				throw new UnsupportedSummary();
			}
			return value;
		}).toList();
		List<String> clauses = new ArrayList<>();
		for (int index = 0; index < values.size(); index++) {
			SignatureFeature value = values.get(index);
			clauses.add(signatureClause(value, index == values.size() - 1));
		}
		return new RenderedItem(
				FactType.SIGNATURE_FEATURE,
				SIGNATURE_TEMPLATE,
				String.join(" ", clauses),
				unique(values.stream().map(SourceObservation::keyword).toList()),
				inputs.stream().map(FactInput::factId).toList());
	}

	private static String signatureClause(SignatureFeature value, boolean last) {
		if (SourceObservation.isObservation(value)) {
			return value.label() + (last ? "가 있어요." : "가 있고");
		}
		return switch (value.predicate()) {
			case SELLS -> value.label() + objectParticle(value.label())
					+ (last ? " 판매해요." : " 판매하고");
			case OFFERS -> value.label() + objectParticle(value.label())
					+ (last ? " 제공해요." : " 제공하고");
			case HAS -> value.label() + subjectParticle(value.label())
					+ (last ? " 있어요." : " 있고");
		};
	}

	private static RenderedItem atomic(FactInput input) {
		return switch (input.type()) {
			case REPRESENTATIVE_MENU -> menu(input);
			case PARKING -> parking(input);
			case PRICE_RANGE -> price(input);
			case SIGNATURE_FEATURE, BUSINESS_HOURS -> throw new UnsupportedSummary();
		};
	}

	private static RenderedItem menu(FactInput input) {
		if (!(input.value() instanceof RepresentativeMenu value)) {
			throw new UnsupportedSummary();
		}
		return item(input, MENU_TEMPLATE,
				"출처에 " + value.name() + " 메뉴가 소개돼 있어요.",
				value.name());
	}

	private static RenderedItem parking(FactInput input) {
		if (!(input.value() instanceof Parking value)) {
			throw new UnsupportedSummary();
		}
		return switch (value.availability()) {
			case AVAILABLE -> item(input, PARKING_TEMPLATE, "출처에는 주차 가능으로 안내돼 있어요.", "주차 가능");
			case UNAVAILABLE -> item(input, PARKING_TEMPLATE, "출처에는 주차 불가로 안내돼 있어요.", "주차 불가");
		};
	}

	private static RenderedItem price(FactInput input) {
		if (!(input.value() instanceof PriceRange value)) {
			throw new UnsupportedSummary();
		}
		String prefix = value.subject() != null ? value.subject() + " "
				: value.basis() == com.pinpop.placeenrichment.domain.research.ResearchFact.PriceBasis.PERSON
						? "1인 " : "";
		String amount;
		String sentence;
		if (value.minimumKrw() != null && value.maximumKrw() != null
				&& value.minimumKrw().equals(value.maximumKrw())) {
			amount = value.minimumKrw() + "원";
			sentence = "가격은 " + amount + "이에요.";
		}
		else if (value.minimumKrw() != null && value.maximumKrw() != null) {
			amount = value.minimumKrw() + "원~" + value.maximumKrw() + "원";
			sentence = "가격은 " + amount + "이에요.";
		}
		else if (value.minimumKrw() != null) {
			amount = value.minimumKrw() + "원부터";
			sentence = "가격은 " + amount + "예요.";
		}
		else if (value.maximumKrw() != null) {
			amount = value.maximumKrw() + "원 이하";
			sentence = "가격은 " + amount + "예요.";
		}
		else {
			throw new UnsupportedSummary();
		}
		return item(input, PRICE_TEMPLATE, "출처에 기재된 " + prefix + sentence, prefix + amount);
	}

	private static RenderedItem item(
			FactInput input, String template, String text, String keyword) {
		return new RenderedItem(input.type(), template, text,
				List.of(keyword), List.of(input.factId()));
	}

	private static List<String> unique(List<String> values) {
		return List.copyOf(new LinkedHashSet<>(values));
	}

	private static String objectParticle(String value) {
		return hasJongseong(value) ? "을" : "를";
	}

	private static String subjectParticle(String value) {
		return hasJongseong(value) ? "이" : "가";
	}

	private static boolean hasJongseong(String value) {
		int codePoint = value.codePointBefore(value.length());
		return codePoint >= 0xac00 && codePoint <= 0xd7a3
				? (codePoint - 0xac00) % 28 != 0 : true;
	}
}
