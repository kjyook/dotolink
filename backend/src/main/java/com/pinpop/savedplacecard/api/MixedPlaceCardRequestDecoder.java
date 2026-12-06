package com.pinpop.savedplacecard.api;

import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.in.SaveMixedPlaceCardBatchUseCase.*;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;
import tools.jackson.databind.JsonNode;

/** Parses only the exact tagged request; no provider facts can be supplied in a private branch. */
final class MixedPlaceCardRequestDecoder {
    static Request parse(byte[] bytes) {
        JsonNode root = SavedPlaceCardRequestDecoder.parseSingleDocument(bytes);
        exact(root, "url", "saveProof", "idempotencyKey", "selections");
        String url = text(root.get("url")), key = text(root.get("idempotencyKey"));
        if (!key.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) throw invalid();
        var proofNode = root.get("saveProof");
        String proof = proofNode.isNull() ? null : text(proofNode);
        if (proof != null && !SavedPlaceCardRequestDecoder.validProof(proof)) throw invalid();
        var values = root.get("selections");
        if (!values.isArray() || values.isEmpty() || values.size() > 10) throw invalid();
        var selected = new ArrayList<Selection>();
        for (JsonNode value : values) {
            if (!value.isObject() || !value.has("origin")) throw invalid();
            switch (text(value.get("origin"))) {
                case "KAKAO_VERIFIED" -> {
                    exact(value, "origin", "candidateId", "sourceInformationChoice");
                    var choice = value.get("sourceInformationChoice");
                    exact(choice, "expectedCardId", "expectedRevision", "decision");
                    UUID card = choice.get("expectedCardId").isNull() ? null : UUID.fromString(text(choice.get("expectedCardId")));
                    if (card != null && !card.toString().equals(text(choice.get("expectedCardId")))) throw invalid();
                    var revisionNode = choice.get("expectedRevision");
                    if (!revisionNode.isNull() && (!revisionNode.isIntegralNumber() || !revisionNode.canConvertToLong())) throw invalid();
                    Long revision = revisionNode.isNull() ? null : revisionNode.longValue();
                    selected.add(new Kakao(text(value.get("candidateId")), new com.pinpop.savedplacecard.domain.SourceInformationChoice(card, revision,
                            com.pinpop.savedplacecard.domain.SourceInformationChoice.Decision.valueOf(text(choice.get("decision"))))));
                }
                case "USER_CONFIRMED" -> {
                    exact(value, "origin", "draftId", "name", "address", "longitude", "latitude", "note");
                    String draft = text(value.get("draftId"));
                    UUID draftId = UUID.fromString(draft);
                    if (!draftId.toString().equals(draft)) throw invalid();
                    selected.add(new PrivatePlace(new UserConfirmedPlace(draftId, text(value.get("name")), text(value.get("address")),
                            text(value.get("longitude")), text(value.get("latitude")), value.get("note").isNull() ? null : text(value.get("note")))));
                }
                default -> throw invalid();
            }
        }
        return new Request(url, proof, key, java.util.List.copyOf(selected));
    }
    private static void exact(JsonNode value, String... keys) {
        if (value == null || !value.isObject() || value.size() != keys.length) throw invalid();
        for (String key : keys) if (!value.has(key)) throw invalid();
    }
    private static String text(JsonNode value) { if (value == null || !value.isString()) throw invalid(); return value.stringValue(); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid mixed save request"); }
    record Request(String url, String proof, String key, java.util.List<Selection> selections) {
        @Override public String toString() { return "MixedSaveRequest[redacted]"; }
    }
}
