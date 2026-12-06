package com.pinpop.savedplacecard.api.query;

import java.time.Instant;
import java.time.format.DateTimeFormatterBuilder;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV3;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.node.ObjectNode;

final class SavedPlaceCardDetailV3HttpResponses {
    static final int MAX_BYTES = 1_048_576;
    private SavedPlaceCardDetailV3HttpResponses() { }
    static ResponseEntity<byte[]> detail(SavedPlaceCardDetailV3 value) { return detail(value, false); }
    static ResponseEntity<byte[]> detail(SavedPlaceCardDetailV3 value, boolean includeMapSaved) {
        try {
            var json = SavedPlaceCardQueryJson.mapper();
            ObjectNode root = json.createObjectNode();
            root.put("schemaVersion", includeMapSaved ? "pinpop-saved-place-card-detail.v5" : "pinpop-saved-place-card-detail.v3");
            if (value instanceof SavedPlaceCardDetailV3.Kakao kakao) { {
                var inherited = SavedPlaceCardDetailV2HttpResponses.detail(kakao.detail(), includeMapSaved);
                if (inherited.getStatusCode().value() != 200 || inherited.getBody() == null) return unavailable();
                root.put("origin", "KAKAO_VERIFIED"); root.set("detail", json.readTree(inherited.getBody()));
                if (kakao.sourceInformation() == null) root.putNull("sourceInformation");
                else {
                    var info = root.putObject("sourceInformation");
                    info.put("sourceUrl", kakao.sourceInformation().sourceUrl());
                    info.put("summary", kakao.sourceInformation().summary());
                    var texts = info.putArray("displayTexts"); kakao.sourceInformation().displayTexts().forEach(diagnosticInput -> texts.add(diagnosticInput));
                }
            } } else { if (value instanceof SavedPlaceCardDetailV3.Personal personal) { {
                root.put("origin", "USER_CONFIRMED"); root.putNull("sourceInformation");
                var detail = root.putObject("detail"); var card = detail.putObject("card"); var original = personal.card();
                card.put("id", original.id().toString()); card.put("relationship", original.relationship().name());
                card.put("storageState", original.storageState().name()); card.put("savedAt", instant(original.savedAt()));
                card.put("lastSavedAt", instant(original.lastSavedAt())); card.put("updatedAt", instant(original.updatedAt())); card.put("revision", original.revision());
                var source = detail.putObject("source"); source.put("url", personal.sourceUrl()); source.put("platform", "INSTAGRAM");
                var place = detail.putObject("place"); var input = personal.place(); place.put("kind", "USER_CONFIRMED");
                place.put("name", input.name()); place.put("address", input.address()); place.put("longitude", input.longitude()); place.put("latitude", input.latitude());
                place.put("confirmedAt", instant(personal.confirmedAt())); detail.put("privateNote", input.note());
            } } else { return unavailable(); } }
            byte[] bytes = json.writeValueAsBytes(root);
            return bytes.length <= MAX_BYTES ? SavedPlaceCardQueryHttpResponses.successBytes(bytes) : unavailable();
        } catch (RuntimeException invalid) { return unavailable(); }
    }
    private static String instant(Instant value) { return new DateTimeFormatterBuilder().appendInstant(6).toFormatter().format(value); }
    private static ResponseEntity<byte[]> unavailable() { return SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE); }
}
