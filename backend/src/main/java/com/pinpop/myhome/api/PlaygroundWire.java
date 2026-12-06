package com.pinpop.myhome.api;

import com.pinpop.myhome.application.port.in.HttpOutcome;
import com.pinpop.myhome.application.port.in.PlaygroundFailure;
import com.pinpop.myhome.application.port.in.PlaygroundModels;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/** Canonical playground wire projection; receipts store the framed bytes produced here. */
public final class PlaygroundWire {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private PlaygroundWire() {}

    /** Frames a terminal result as 4-byte status + JSON body. */
    public static byte[] terminal(PlaygroundModels.Terminal terminal) {
        if (terminal.failure() != null) return frame(terminal.failure().code().status(), JSON.writeValueAsBytes(error(terminal.failure())));
        return frame(200, JSON.writeValueAsBytes(body(terminal.value())));
    }

    static ResponseEntity<byte[]> stored(byte[] representation) {
        if (representation.length < 6 || representation.length > 16388) throw new IllegalArgumentException("Invalid stored representation");
        var data = ByteBuffer.wrap(representation);
        int status = data.getInt();
        if (status != 200 && status != 404 && status != 409) throw new IllegalArgumentException("Invalid stored result");
        byte[] body = new byte[data.remaining()];
        data.get(body);
        return response(status, body);
    }

    static ResponseEntity<byte[]> json(Object value) { return response(200, JSON.writeValueAsBytes(body(value))); }

    static ResponseEntity<byte[]> noContent() {
        return HttpOutcomeResponse.of(ResponseEntity.status(204).header("Cache-Control", "no-store").<byte[]>build(), HttpOutcome.Result.GOOD);
    }

    static ResponseEntity<byte[]> failure(PlaygroundFailure failure) {
        return response(failure.code().status(), JSON.writeValueAsBytes(error(failure)));
    }

    private static Object body(Object value) {
        return switch (value) {
            case PlaygroundModels.State state -> state(state);
            case PlaygroundModels.ScratchResult r -> ordered("ticketId", r.ticketId().toString(), "source", r.source(), "prize", r.prize(),
                "balance", r.balance());
            case PlaygroundModels.TenStart r -> ordered("playId", r.playId().toString(), "seed", r.seed(), "generatorVersion", "acorn-ten-gen-v1",
                "startedAt", time(r.startedAt()), "endsAt", time(r.endsAt()), "finishDeadline", time(r.finishDeadline()));
            case PlaygroundModels.TenFinish r -> ordered("playId", r.playId().toString(), "score", r.score(), "boardsCleared", r.boardsCleared(),
                "truncatedAt", r.truncatedAt(), "reward", r.reward(), "rewardBlocked", r.rewardBlocked(),
                "dailyBest", r.dailyBest(), "balance", r.balance(), "earnedToday", r.earnedToday());
            case PlaygroundModels.OddEvenRound r -> ordered("chainId", r.chainId().toString(), "round", r.round(), "outcome", r.outcome(),
                "revealedCount", r.revealedCount(), "credited", r.credited(), "chainAmount", r.chainAmount(), "choiceExpiresAt", time(r.choiceExpiresAt()),
                "doubleUpAllowed", r.doubleUpAllowed(), "blockedReason", r.blockedReason(), "balance", r.balance(), "netToday", r.netToday(),
                "closedReason", r.closedReason());
            case PlaygroundModels.Collect r -> ordered("chainId", r.chainId().toString(), "status", r.status(), "balance", r.balance());
            case PlaygroundModels.Ranking r -> ranking(r);
            case Map<?, ?> map -> map;
            default -> throw new IllegalArgumentException("Unknown playground value");
        };
    }

    private static Map<String, Object> state(PlaygroundModels.State s) {
        var tickets = ordered("available", s.ticketsAvailable(), "unrevealed", s.unrevealed().stream().map(t ->
            ordered("ticketId", t.ticketId().toString(), "source", t.source(), "prize", t.prize(), "openedAt", time(t.openedAt()))).toList());
        var active = s.activePlay() == null ? null : activePlay(s.activePlay());
        var ten = ordered("playsUsed", s.tenPlaysUsed(), "limit", 3, "bestToday", s.tenBestToday(), "activePlay", active);
        var chain = s.openChain() == null ? null : ordered("chainId", s.openChain().chainId().toString(), "round", s.openChain().round(),
            "chainAmount", s.openChain().chainAmount(), "choiceExpiresAt", time(s.openChain().choiceExpiresAt()),
            "doubleUpAllowed", s.openChain().doubleUpAllowed(), "blockedReason", s.openChain().blockedReason());
        var oddEven = ordered("status", s.oddEvenStatus(), "closedReason", s.closedReason(), "netToday", s.netToday(), "lossLimit", 60,
            "lossStreak", s.lossStreak(), "openChain", chain);
        Map<String, Object> league = null;
        if (s.league() != null) {
            var l = s.league();
            var c = l.celebration();
            league = ordered("tier", l.tier(), "weekKey", l.weekKey().toString(), "points", l.points(), "rank", l.rank(), "groupSize", l.groupSize(),
                "state", l.state(), "celebration", c == null ? null : ordered("weekKey", c.weekKey().toString(), "previousTier", c.previousTier(),
                    "newTier", c.newTier(), "outcome", c.outcome(), "rank", c.rank(), "reward", c.reward(), "creditStatus", c.creditStatus()));
        }
        return ordered("schemaVersion", "acorn-playground.v2", "serverTime", time(s.serverTime()), "kstDate", s.kstDate().toString(),
            "rulesVersion", "playground-v2", "balance", s.balance(), "earnedToday", s.earnedToday(), "tickets", tickets, "ten", ten, "oddEven", oddEven,
            "league", league, "profile", ordered("displayName", s.displayName(), "rankingVisible", s.rankingVisible()));
    }

    private static Map<String, Object> ranking(PlaygroundModels.Ranking r) {
        return ordered("board", r.board(), "periodKey", r.periodKey() == null ? null : r.periodKey().toString(),
            "rows", r.rows().stream().map(row -> ordered("rank", row.rank(), "displayName", row.displayName(),
                "avatar", row.bodyId() == null ? null : ordered("bodyId", row.bodyId(), "outfitId", row.outfitId()),
                "value", row.value(), "anonymous", row.anonymous(), "isMe", row.isMe())).toList(),
            "me", ordered("rank", r.meRank(), "value", r.meValue(), "hidden", r.meHidden()));
    }

    private static Map<String, Object> error(PlaygroundFailure failure) {
        var body = ordered("code", failure.code().name(), "retryable", failure.code().retryable());
        if (failure.blockedReason() != null) body.put("blockedReason", failure.blockedReason());
        if (failure.activePlay() != null) body.put("activePlay", activePlay(failure.activePlay()));
        if (failure.play() != null) body.put("play", ordered("playId", failure.play().playId().toString(), "status", failure.play().status(),
            "score", failure.play().score(), "reward", failure.play().reward(), "dailyBest", failure.play().dailyBest()));
        return body;
    }

    private static Map<String, Object> activePlay(PlaygroundModels.ActivePlay play) {
        return ordered("playId", play.playId().toString(), "startedAt", time(play.startedAt()), "endsAt", time(play.endsAt()),
            "finishDeadline", time(play.finishDeadline()));
    }

    private static String time(Instant value) { return value == null ? null : value.toString(); }

    private static Map<String, Object> ordered(Object... pairs) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return map;
    }

    private static byte[] frame(int status, byte[] body) { return ByteBuffer.allocate(4 + body.length).putInt(status).put(body).array(); }

    private static ResponseEntity<byte[]> response(int status, byte[] body) {
        var outcome = status < 400 ? HttpOutcome.Result.GOOD : status >= 500 ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED;
        return HttpOutcomeResponse.of(ResponseEntity.status(status).header("Cache-Control", "no-store").header("Content-Type", "application/json")
            .contentLength(body.length).body(body), outcome);
    }
}
