package com.pinpop.placeenrichment.domain.summary;

import java.util.StringJoiner;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.research.ResearchFact;

/** Stable closed JSON projection from W3 facts into the W1 persistence contract. */
public final class PlaceEnrichmentFactJson {

	private PlaceEnrichmentFactJson() {
	}

	public static Encoded encode(ResearchFact.Value value) {
		if (value instanceof ResearchFact.SignatureFeature signature) {
			return new Encoded(FactType.SIGNATURE_FEATURE,
					"{\"label\":" + quote(signature.label()) + ",\"predicate\":"
							+ quote(signature.predicate().name()) + "}");
		}
		if (value instanceof ResearchFact.RepresentativeMenu menu) {
			return new Encoded(FactType.REPRESENTATIVE_MENU,
					"{\"name\":" + quote(menu.name()) + "}");
		}
		if (value instanceof ResearchFact.Parking parking) {
			return new Encoded(FactType.PARKING,
					"{\"availability\":" + quote(parking.availability().name()) + "}");
		}
		if (value instanceof ResearchFact.PriceRange price) {
			return new Encoded(FactType.PRICE_RANGE,
					"{\"basis\":" + quote(price.basis().name())
							+ ",\"currency\":\"KRW\",\"maximumKrw\":" + number(price.maximumKrw())
							+ ",\"minimumKrw\":" + number(price.minimumKrw())
							+ ",\"subject\":" + nullable(price.subject()) + "}");
		}
		if (value instanceof ResearchFact.BusinessHours hours) {
			return new Encoded(FactType.BUSINESS_HOURS, hours(hours));
		}
		throw new IllegalArgumentException("unsupported research fact value");
	}

	private static String hours(ResearchFact.BusinessHours value) {
		StringJoiner days = new StringJoiner(",", "[", "]");
		value.days().forEach(day -> days.add("{\"breakIntervals\":"
				+ intervals(day.breakIntervals()) + ",\"day\":" + quote(day.day().name())
				+ ",\"openIntervals\":" + intervals(day.openIntervals())
				+ ",\"status\":" + quote(day.status().name()) + "}"));
		StringJoiner exceptions = new StringJoiner(",", "[", "]");
		value.exceptions().forEach(exception -> exceptions.add("{\"breakIntervals\":"
				+ intervals(exception.breakIntervals()) + ",\"kind\":"
				+ quote(exception.kind().name()) + ",\"label\":" + quote(exception.label())
				+ ",\"openIntervals\":" + intervals(exception.openIntervals())
				+ ",\"status\":" + quote(exception.status().name()) + "}"));
		return "{\"days\":" + days + ",\"exceptions\":" + exceptions
				+ ",\"timeZone\":" + quote(value.timeZone()) + "}";
	}

	private static String intervals(java.util.List<ResearchFact.Interval> values) {
		StringJoiner result = new StringJoiner(",", "[", "]");
		values.forEach(interval -> result.add("{\"end\":" + quote(interval.end())
				+ ",\"endsNextDay\":" + interval.endsNextDay()
				+ ",\"start\":" + quote(interval.start()) + "}"));
		return result.toString();
	}

	private static String number(Long value) {
		return value == null ? "null" : value.toString();
	}

	private static String nullable(String value) {
		return value == null ? "null" : quote(value);
	}

	private static String quote(String value) {
		StringBuilder result = new StringBuilder(value.length() + 2).append('"');
		for (int index = 0; index < value.length(); index++) {
			char current = value.charAt(index);
			switch (current) {
				case '"' -> result.append("\\\"");
				case '\\' -> result.append("\\\\");
				case '\b' -> result.append("\\b");
				case '\f' -> result.append("\\f");
				case '\n' -> result.append("\\n");
				case '\r' -> result.append("\\r");
				case '\t' -> result.append("\\t");
				default -> {
					if (current < 0x20) {
						result.append("\\u%04x".formatted((int) current));
					}
					else {
						result.append(current);
					}
				}
			}
		}
		return result.append('"').toString();
	}

	public record Encoded(FactType type, String json) {
	}
}
