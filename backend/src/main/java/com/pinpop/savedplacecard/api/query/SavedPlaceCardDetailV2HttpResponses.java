package com.pinpop.savedplacecard.api.query;

import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.BusinessHours;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.Citation;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.Fact;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Appends the v2 namespaces to the already-validated and serialized v1 member prefix. */
final class SavedPlaceCardDetailV2HttpResponses {

	private SavedPlaceCardDetailV2HttpResponses() {
	}

	static ResponseEntity<byte[]> detail(SavedPlaceCardDetailV2 detail) { return detail(detail, false); }
    static ResponseEntity<byte[]> detail(SavedPlaceCardDetailV2 detail, boolean includeMapSaved) {
		try {
			ResponseEntity<byte[]> inherited = SavedPlaceCardQueryHttpResponses
					.detail(detail.inherited(), includeMapSaved);
			if (inherited.getStatusCode().value() != 200 || inherited.getBody() == null) {
				return SavedPlaceCardQueryHttpResponses.problem(
						SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
			}
			ObjectNode root = (ObjectNode) SavedPlaceCardQueryJson.mapper()
					.readTree(inherited.getBody());
			root.put("schemaVersion", includeMapSaved ? "pinpop-saved-place-card-detail-map-aware.v1" : "pinpop-saved-place-card-detail.v2");
			root.set("sourceContexts", sourceContexts(detail));
			root.set("sharedPlaceClaims", sharedClaims(detail));
			if (detail.placeEnrichment() == null) {
				root.putNull("placeEnrichment");
			}
			else {
				root.set("placeEnrichment", enrichment(detail.placeEnrichment()));
			}
			byte[] bytes = SavedPlaceCardQueryJson.mapper().writeValueAsBytes(root);
			return bytes.length <= 262_144 ? SavedPlaceCardQueryHttpResponses.successBytes(bytes)
					: SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
		}
		catch (RuntimeException failure) {
			return SavedPlaceCardQueryHttpResponses.problem(
					SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
		}
	}

	private static ArrayNode sourceContexts(SavedPlaceCardDetailV2 detail) {
		ArrayNode result = array();
		for (var context : detail.sourceContexts()) {
			ObjectNode item = object();
			item.put("sourceId", context.sourceId().toString());
			item.put("sourceContextId", context.sourceContextId());
			item.put("status", context.status());
			if (context.summary() == null) {
				item.putNull("summary");
			}
			else {
				item.put("summary", context.summary());
			}
			item.set("keywords", strings(context.keywords()));
			ArrayNode mentioned = array();
			context.mentionedItems().forEach(value -> {
				ObjectNode node = object();
				node.put("type", value.type());
				node.put("text", value.text());
				mentioned.add(node);
			});
			item.set("mentionedItems", mentioned);
			ArrayNode hours = array();
			context.businessHours().forEach(value -> {
				ObjectNode node = object();
				node.put("text", value.text());
				node.put("provenance", value.provenance());
				hours.add(node);
			});
			item.set("businessHours", hours);
			result.add(item);
		}
		return result;
	}

	private static ArrayNode sharedClaims(SavedPlaceCardDetailV2 detail) {
		ArrayNode result = array();
		detail.sharedPlaceClaims().forEach(value -> {
			ObjectNode node = object();
			node.put("sourceId", value.sourceId().toString());
			node.put("attributeType", value.attributeType());
			node.put("text", value.text());
			result.add(node);
		});
		return result;
	}

	private static ObjectNode enrichment(SavedPlaceCardDetailV2.PlaceEnrichment value) {
		ObjectNode result = object();
		result.put("status", value.status());
		if (value.researchedAt() == null) {
			result.putNull("researchedAt");
		}
		else {
			result.put("researchedAt", value.researchedAt().toString());
		}
		ArrayNode facts = array();
		value.facts().forEach(fact -> {
			ObjectNode node = object();
			node.put("id", fact.id().toString());
			node.put("type", fact.type());
			node.set("value", factValue(fact));
			node.set("citationIds", uuids(fact.citationIds()));
			facts.add(node);
		});
		result.set("facts", facts);
		ArrayNode citations = array();
		value.citations().forEach(citation -> {
			ObjectNode node = object();
			node.put("id", citation.id().toString());
			node.put("sourceKind", citation.sourceKind());
			node.put("retrievalMethod", citation.retrievalMethod());
			node.put("sourceUrl", citation.sourceUrl());
			if (citation.sourceTitle() == null) {
				node.putNull("sourceTitle");
			}
			else {
				node.put("sourceTitle", citation.sourceTitle());
			}
			if (citation.publishedAt() == null) node.putNull("publishedAt");
			else node.put("publishedAt", citation.publishedAt().toString());
			node.put("observedAt", citation.observedAt().toString());
			citations.add(node);
		});
		result.set("citations", citations);
		ArrayNode summaries = array();
		value.summaryItems().forEach(summary -> {
			ObjectNode node = object();
			node.put("topic", summary.topic());
			node.put("text", summary.text());
			node.set("factIds", uuids(summary.factIds()));
			node.set("citationIds", uuids(summary.citationIds()));
			summaries.add(node);
		});
		result.set("summaryItems", summaries);
		result.set("keywords", strings(value.keywords()));
		result.set("businessHours", businessHours(value.businessHours(), value.citations()));
		return result;
	}

	private static ObjectNode factValue(Fact fact) {
		JsonNode value = fact.value();
		ObjectNode result = object();
		switch (fact.type() ){
			case "SIGNATURE_FEATURE" -> {
				result.put("label", value.get("label").textValue());
				result.put("predicate", value.get("predicate").textValue());
			}
			case "REPRESENTATIVE_MENU" -> { result.put("name", value.get("name").textValue()); }
			case "PARKING" -> { result.put("availability", value.get("availability").textValue()); }
			case "PRICE_RANGE" -> {
				result.put("currency", value.get("currency").textValue());
				putNullableLong(result, "minimumKrw", value.get("minimumKrw"));
				putNullableLong(result, "maximumKrw", value.get("maximumKrw"));
				result.put("basis", value.get("basis").textValue());
				putNullableText(result, "subject", value.get("subject"));
			}
			default -> { throw new IllegalArgumentException("invalid fact type"); }
		}
		return result;
	}

	private static ObjectNode businessHours(BusinessHours value, java.util.List<Citation> citations) {
		ObjectNode result = object();
		result.put("status", value.status());
		if (!"AVAILABLE".equals(value.status())) {
			return result;
		}
		result.set("value", structuredHours(value.value()));
		result.put("provenance", citations.stream()
				.filter(citation -> value.citationIds().contains(citation.id())).findFirst()
				.orElseThrow().sourceKind());
		result.put("observedAt", value.observedAt().toString());
		result.set("citationIds", uuids(value.citationIds()));
		return result;
	}

	private static ObjectNode structuredHours(JsonNode value) {
		ObjectNode result = object();
		result.put("timeZone", value.get("timeZone").textValue());
		ArrayNode days = array();
		value.get("days").forEach(day -> days.add(schedule(day, true)));
		result.set("days", days);
		ArrayNode exceptions = array();
		value.get("exceptions").forEach(item -> {
			ObjectNode node = object();
			node.put("kind", item.get("kind").textValue());
			node.put("label", item.get("label").textValue());
			node.put("status", item.get("status").textValue());
			node.set("openIntervals", intervals(item.get("openIntervals")));
			node.set("breakIntervals", intervals(item.get("breakIntervals")));
			exceptions.add(node);
		});
		result.set("exceptions", exceptions);
		return result;
	}

	private static ObjectNode schedule(JsonNode value, boolean includeDay) {
		ObjectNode result = object();
		if (includeDay) {
			result.put("day", value.get("day").textValue());
		}
		result.put("status", value.get("status").textValue());
		result.set("openIntervals", intervals(value.get("openIntervals")));
		result.set("breakIntervals", intervals(value.get("breakIntervals")));
		return result;
	}

	private static ArrayNode intervals(JsonNode value) {
		ArrayNode result = array();
		value.forEach(interval -> {
			ObjectNode node = object();
			node.put("start", interval.get("start").textValue());
			node.put("end", interval.get("end").textValue());
			node.put("endsNextDay", interval.get("endsNextDay").booleanValue());
			result.add(node);
		});
		return result;
	}

	private static ArrayNode strings(Iterable<String> values) {
		ArrayNode result = array();
		values.forEach(diagnosticInput -> result.add(diagnosticInput));
		return result;
	}

	private static ArrayNode uuids(Iterable<UUID> values) {
		ArrayNode result = array();
		values.forEach(value -> result.add(value.toString()));
		return result;
	}

	private static void putNullableLong(ObjectNode target, String name, JsonNode value) {
		if (value.isNull()) {
			target.putNull(name);
		}
		else {
			target.put(name, value.longValue());
		}
	}

	private static void putNullableText(ObjectNode target, String name, JsonNode value) {
		if (value.isNull()) {
			target.putNull(name);
		}
		else {
			target.put(name, value.textValue());
		}
	}

	private static ObjectNode object() {
		return SavedPlaceCardQueryJson.mapper().createObjectNode();
	}

	private static ArrayNode array() {
		return SavedPlaceCardQueryJson.mapper().createArrayNode();
	}
}
