package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.port.in.*;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Closes every operation with PLAYGROUND_UNAVAILABLE while the gate is shut (no playground DB access) and
 * records {@code pinpop.myhome.playground.operation{operation,outcome}} without identifiers or scores.
 */
final class GatedPlaygroundUseCase implements PlaygroundUseCase, PlaygroundRankingUseCase {
    static final String METRIC = "pinpop.myhome.playground.operation";
    private final PlaygroundUseCase games;
    private final PlaygroundRankingUseCase rankings;
    private final BooleanSupplier gate;
    private final MeterRegistry registry;

    GatedPlaygroundUseCase(PlaygroundUseCase games, PlaygroundRankingUseCase rankings, BooleanSupplier gate, MeterRegistry registry) {
        this.games = games; this.rankings = rankings; this.gate = gate; this.registry = registry;
    }

    @Override public PlaygroundModels.State state(UUID owner) { return run("state", () -> games.state(owner)); }
    @Override public PlaygroundModels.Reply openScratch(UUID owner, UUID requestId) { return run("scratch_open", () -> games.openScratch(owner, requestId)); }
    @Override public void revealScratch(UUID owner, UUID ticketId) { run("scratch_reveal", () -> { games.revealScratch(owner, ticketId); return null; }); }
    @Override public PlaygroundModels.Reply startTen(UUID owner, UUID requestId) { return run("ten_start", () -> games.startTen(owner, requestId)); }
    @Override public PlaygroundModels.Reply finishTen(UUID owner, UUID requestId, UUID playId, List<Move> moves) {
        return run("ten_finish", () -> games.finishTen(owner, requestId, playId, moves));
    }
    @Override public PlaygroundModels.Reply oddEvenRound(UUID owner, UUID requestId, UUID chainId, Integer stake, String guess) {
        return run("odd_even_round", () -> games.oddEvenRound(owner, requestId, chainId, stake, guess));
    }
    @Override public PlaygroundModels.Reply collect(UUID owner, UUID requestId, UUID chainId) { return run("odd_even_collect", () -> games.collect(owner, requestId, chainId)); }
    @Override public boolean rankingVisible(UUID owner, boolean visible) { return run("settings", () -> games.rankingVisible(owner, visible)); }
    @Override public void acknowledgeCelebration(UUID owner, LocalDate weekKey) {
        run("celebration_ack", () -> { games.acknowledgeCelebration(owner, weekKey); return null; });
    }
    @Override public void joinLeague(UUID owner) { run("league_join", () -> { games.joinLeague(owner); return null; }); }
    /** The league board is a first-request entry, so it joins the current league before reading it. */
    @Override public PlaygroundModels.Ranking ranking(UUID owner, Board board) {
        return run("ranking", () -> {
            if (board == Board.LEAGUE) games.joinLeague(owner);
            return rankings.ranking(owner, board);
        });
    }

    private <T> T run(String operation, Supplier<T> action) {
        long started = System.nanoTime();
        String outcome = "error";
        try {
            if (!gate.getAsBoolean()) { outcome = "unavailable"; throw new PlaygroundFailure(PlaygroundFailure.Code.PLAYGROUND_UNAVAILABLE); }
            T result = action.get();
            outcome = "success";
            return result;
        } catch (PlaygroundFailure failure) {
            outcome = failure.code() == PlaygroundFailure.Code.PLAYGROUND_UNAVAILABLE ? "unavailable" : "rejected";
            throw failure;
        } catch (MyHomeAccessUseCase.Denied denied) {
            outcome = "rejected";
            throw denied;
        } finally {
            try {
                Timer.builder(METRIC).tag("operation", operation).tag("outcome", outcome).register(registry)
                    .record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
            } catch (RuntimeException ignored) { /* Metrics never change the request result. */ }
        }
    }
}
