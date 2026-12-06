package com.pinpop.myhome.domain;

import java.util.List;

/** Server scoring of a move log; truncates at the first invalid move and scores only the valid prefix. */
public final class AcornTenReplay {
    public static final int ROUND_MS = 120_000;
    public static final int CLOCK_SKEW_MS = 2_000;
    public static final int MIN_MOVE_GAP_MS = 100;
    public static final int MAX_MOVES = 800;
    public static final int CLEAR_BONUS = 10;

    /** {@code [board, c0, r0, c1, r1, t]}; values outside int range are rejected by the decoder. */
    public record Move(long board, int c0, int r0, int c1, int r1, int t) {}
    public record Result(int score, int boardsCleared, long boardIndex, Integer truncatedAt) {}

    private AcornTenReplay() {}

    /** {@code maxT} is {@code min(120000, elapsedSinceStart + 2000)} at finish receipt. */
    public static Result replay(byte[] seed, List<Move> moves, int maxT) {
        long boardIndex = 0;
        int[] cells = AcornTenGenerator.generate(seed, 0).cells();
        int score = 0, cleared = 0, previousT = -1;
        int limit = Math.min(moves.size(), MAX_MOVES);
        for (int index = 0; index < limit; index++) {
            var move = moves.get(index);
            if (move.board() != boardIndex
                    || move.c0() < 0 || move.c0() > move.c1() || move.c1() >= AcornTenGenerator.COLUMNS
                    || move.r0() < 0 || move.r0() > move.r1() || move.r1() >= AcornTenGenerator.ROWS
                    || move.t() < 0 || move.t() > ROUND_MS || move.t() > maxT
                    || (previousT >= 0 && move.t() - previousT < MIN_MOVE_GAP_MS))
                return new Result(score, cleared, boardIndex, index);
            int sum = 0, acorns = 0;
            for (int r = move.r0(); r <= move.r1(); r++) for (int c = move.c0(); c <= move.c1(); c++) {
                int value = cells[r * AcornTenGenerator.COLUMNS + c];
                sum += value;
                if (value > 0) acorns++;
            }
            if (acorns == 0 || sum != AcornTenGenerator.TARGET) return new Result(score, cleared, boardIndex, index);
            for (int r = move.r0(); r <= move.r1(); r++) for (int c = move.c0(); c <= move.c1(); c++) cells[r * AcornTenGenerator.COLUMNS + c] = 0;
            score += acorns;
            previousT = move.t();
            boolean empty = true;
            for (int value : cells) if (value != 0) { empty = false; break; }
            if (empty) {
                score += CLEAR_BONUS;
                cleared++;
                cells = AcornTenGenerator.generate(seed, ++boardIndex).cells();
            } else if (!AcornTenGenerator.hasValidRectangle(cells)) {
                cells = AcornTenGenerator.generate(seed, ++boardIndex).cells();
            }
        }
        return new Result(score, cleared, boardIndex, moves.size() > MAX_MOVES ? MAX_MOVES : null);
    }
}
