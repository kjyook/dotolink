package com.pinpop.myhome.api;

import com.pinpop.myhome.application.port.in.*;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/** Canonical wire projection. Persistence treats this framed representation as opaque bytes. */
public final class MyHomeWire {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private MyHomeWire() {}
    public static byte[] terminal(MyHomeStorageUseCase.Decision result) {
        if (result.rejection() == null) return frame(200, JSON.writeValueAsBytes(Map.of(
            "requestId", result.requestId().toString(), "outcome", "SAVED", "customization", result.customization())));
        var failure = new MyHomeFailure(result.rejection(), result.customization(), null);
        return frame(status(failure.code()), JSON.writeValueAsBytes(errorBody(failure)));
    }
    public static ResponseEntity<byte[]> stored(byte[] representation) {
        if (representation.length < 6 || representation.length > 16388) throw new IllegalArgumentException("Invalid stored representation");
        var data = ByteBuffer.wrap(representation); int status = data.getInt();
        if (status != 200 && status != 404 && status != 409) throw new IllegalArgumentException("Invalid stored result");
        byte[] body = new byte[data.remaining()]; data.get(body);
        return response(status, body, status == 200 ? HttpOutcome.Result.GOOD : HttpOutcome.Result.EXCLUDED);
    }
    public static ResponseEntity<byte[]> state(MyHomeModels.State result) {
        return json(200, stateBody(result));
    }
    public static byte[] monetary(MyHomeEconomyUseCase.Decision result) {
        if (result.rejection() != null) {
            var failure = new MyHomeFailure(result.rejection(), null, result.currentOffer());
            return frame(status(failure.code()), JSON.writeValueAsBytes(errorBody(failure)));
        }
        var body = new LinkedHashMap<String, Object>();
        body.put("requestId", result.requestId().toString()); body.put("outcome", result.outcome());
        body.put(result.purchase() ? "chargedAmount" : "amount", result.amount()); body.put("home", stateBody(result.home()));
        return frame(200, JSON.writeValueAsBytes(body));
    }
    private static Map<String,Object> stateBody(MyHomeModels.State result) {
        var body = new LinkedHashMap<String, Object>();
        body.put("serverTime", result.serverTime().toString()); body.put("catalogVersion", result.catalogVersion());
        body.put("economyVersion", result.economyVersion()); body.put("customization", result.customization());
        body.put("wallet", result.wallet()); body.put("ownedItemIds", result.ownedItemIds());
        body.put("quests", result.quests().stream().map(q -> {
            var row = new LinkedHashMap<String, Object>();
            row.put("questId", q.questId()); row.put("periodKey", q.periodKey()); row.put("progress", q.progress());
            row.put("goal", q.goal()); row.put("rewardAmount", q.rewardAmount()); row.put("status", q.status().name());
            row.put("claimUntil", q.claimUntil() == null ? null : q.claimUntil().toString()); return row;
        }).toList());
        body.put("syncPending", result.syncPending()); body.put("syncPendingReason", result.syncPendingReason().name());
        return body;
    }
    public static ResponseEntity<byte[]> json(int status, Object value) { return response(status, JSON.writeValueAsBytes(value), HttpOutcome.Result.GOOD); }
    public static ResponseEntity<byte[]> failure(MyHomeFailure failure) { return response(status(failure.code()), JSON.writeValueAsBytes(errorBody(failure)),
        failure.code() == MyHomeFailure.Code.HOME_UNAVAILABLE ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED); }
    public static ResponseEntity<byte[]> unavailable() { return failure(new MyHomeFailure(MyHomeFailure.Code.HOME_UNAVAILABLE, null, null)); }
    public static ResponseEntity<byte[]> invalid(int status) { return response(status, JSON.writeValueAsBytes(Map.of("code", "INVALID_REQUEST", "retryable", false)), HttpOutcome.Result.EXCLUDED); }
    private static Map<String, Object> errorBody(MyHomeFailure failure) {
        var body = new LinkedHashMap<String, Object>(); body.put("code", failure.code().name()); body.put("retryable", failure.retryable());
        if (failure.currentCustomization() != null) body.put("currentCustomization", failure.currentCustomization());
        if (failure.currentOffer() != null) body.put("currentOffer", failure.currentOffer());
        return body;
    }
    private static int status(MyHomeFailure.Code code) {
        return switch (code) {
            case INVALID_REQUEST -> 400;
            case ITEM_NOT_FOUND, QUEST_NOT_FOUND -> 404;
            case HOME_UNAVAILABLE -> 503;
            default -> 409;
        };
    }
    private static byte[] frame(int status, byte[] body) { return ByteBuffer.allocate(4 + body.length).putInt(status).put(body).array(); }
    private static ResponseEntity<byte[]> response(int status, byte[] body, HttpOutcome.Result outcome) {
        return HttpOutcomeResponse.of(ResponseEntity.status(status).header("Cache-Control", "no-store").header("Content-Type", "application/json")
            .contentLength(body.length).body(body), outcome);
    }
}
