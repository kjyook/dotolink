package com.pinpop.savedplacecard.api.query;

import java.util.Collections;
import com.pinpop.savedplacecard.application.port.in.query.MapFirstSavedEnrichment;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;

/** Same GET, explicit read-only opt-in. Never schedules or retries a provider call. */
final class SavedPlaceCardDetailProjection {
	static final int MAX_BYTES = 2_097_152;
	enum Selector { LEGACY, MAP_FIRST, MAP_FIRST_DESCRIPTION, INVALID }
	private SavedPlaceCardDetailProjection() { }
	static Selector selector(HttpServletRequest request) {
		var values = Collections.list(request.getHeaders("X-PinPop-Enrichment-Projection"));
        if (values.isEmpty()) return Selector.LEGACY;
        if (values.size() != 1) return Selector.INVALID;
        return switch (values.getFirst()) {
            case "map-first-v1" -> Selector.MAP_FIRST;
            case "map-first-v2" -> Selector.MAP_FIRST_DESCRIPTION;
            default -> Selector.INVALID;
        };
	}
	static ResponseEntity<byte[]> wrap(ResponseEntity<byte[]> inherited, MapFirstSavedEnrichment value) {
		return wrap(inherited, value, QueryDiagnosticObserver.NONE);
	}
	static ResponseEntity<byte[]> wrap(ResponseEntity<byte[]> inherited, MapFirstSavedEnrichment value, QueryDiagnosticObserver diagnostics) {
        return wrap(inherited, value, diagnostics, false);
    }
    static ResponseEntity<byte[]> wrap(ResponseEntity<byte[]> inherited, MapFirstSavedEnrichment value,
            QueryDiagnosticObserver diagnostics, boolean description) {
		diagnostics = QueryDiagnosticObserver.safe(diagnostics);
		if (inherited.getStatusCode().value() != 200 || inherited.getBody() == null) return inherited;
		try {
			var json = SavedPlaceCardQueryJson.mapper();
			var detail = json.readTree(inherited.getBody());
			int nestedLimit = switch (detail.path("schemaVersion").stringValue() ){
				case "pinpop-saved-place-card-detail.v2" -> 262_144;
				case "pinpop-saved-place-card-detail.v3", "pinpop-saved-place-card-detail.v5" -> 1_048_576;
				default -> 0;
			};
			if (inherited.getBody().length > nestedLimit) {
				diagnostics.event(QueryDiagnosticObserver.Boundary.PROJECTION, QueryDiagnosticObserver.Result.OVERSIZE, inherited.getBody().length);
				return failure();
			}
			var root = json.createObjectNode(); root.put("schemaVersion", description
                    ? "pinpop-saved-place-card-detail.v6" : "pinpop-saved-place-card-detail.v4");
			root.set("detail", detail);
			if (value == null) root.putNull("mapFirstEnrichment");
			else {
				var enrichment = root.putObject("mapFirstEnrichment"); enrichment.put("status", value.status()); enrichment.put("researchedAt", value.researchedAt().toString());
				enrichment.set("facts", json.valueToTree(value.facts())); enrichment.set("keywords", json.valueToTree(value.keywords()));
				enrichment.set("conflicts", json.valueToTree(value.conflicts())); enrichment.set("warnings", json.valueToTree(value.warnings()));
                if (description) enrichment.set("description", value.description() == null ? json.nullNode() : json.valueToTree(value.description()));
				var citations = enrichment.putArray("citations");
				for (var c : value.citations()) {
					var row = citations.addObject(); row.put("id", c.id().toString()); row.put("sourceKind", c.sourceKind()); row.put("retrievalMethod", c.retrievalMethod());
					row.put("sourceUrl", c.sourceUrl()); row.put("sourceTitle", c.sourceTitle()); row.put("publishedAt", c.publishedAt() == null ? null : c.publishedAt().toString()); row.put("observedAt", c.observedAt().toString());
				}
			}
			if (detail.path("schemaVersion").stringValue().equals("pinpop-saved-place-card-detail.v5")) {
                var v5 = (tools.jackson.databind.node.ObjectNode) detail;
                var base = root.get("mapFirstEnrichment").deepCopy();
                if (description && base instanceof tools.jackson.databind.node.ObjectNode object) object.remove("description");
                v5.set("mapFirstEnrichment", base);
                if (!description) root = v5;
                else if (json.writeValueAsBytes(v5).length > nestedLimit) return failure();
            }
			byte[] body = json.writeValueAsBytes(root);
			diagnostics.event(QueryDiagnosticObserver.Boundary.PROJECTION,
					body.length <= MAX_BYTES ? QueryDiagnosticObserver.Result.RETURNED : QueryDiagnosticObserver.Result.OVERSIZE, body.length);
			return body.length <= MAX_BYTES ? SavedPlaceCardQueryHttpResponses.successBytes(body) : failure();
		}
		catch (RuntimeException invalid) { diagnostics.event(QueryDiagnosticObserver.Boundary.PROJECTION, QueryDiagnosticObserver.Result.UNEXPECTED, 0); return failure(); }
	}
	private static ResponseEntity<byte[]> failure() { return SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR); }
}
