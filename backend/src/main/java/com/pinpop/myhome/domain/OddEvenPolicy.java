package com.pinpop.myhome.domain;

import java.time.Duration;
import java.util.Set;

/** 49% win, 2x payout, daily loss limit 60, 3-loss streak, max 3 double-ups, ordered admission. */
public final class OddEvenPolicy {
    public static final Set<Integer> STAKES = Set.of(5, 10, 20);
    public static final int LOSS_LIMIT = 60;
    public static final int LOSS_STREAK = 3;
    public static final int MAX_ROUNDS = 4;
    public static final int WIN_BELOW = 49;
    public static final Duration CHOICE_WINDOW = Duration.ofMinutes(2);
    public enum Guess { ODD, EVEN }
    public enum Closed { LOSS_STREAK, LOSS_LIMIT }
    /** Ordered round admission codes; the first failing one is returned. There is no profit cap. */
    public enum Blocked { ODD_EVEN_CLOSED, INSUFFICIENT_BALANCE, BALANCE_LIMIT, DAILY_LOSS_LIMIT }

    private OddEvenPolicy() {}

    /** Null when the round may be played with {@code stake}. Nothing is debited on rejection. */
    public static Blocked admission(boolean closed, long balance, int stake, int netToday, long maxBalance) {
        if (closed) return Blocked.ODD_EVEN_CLOSED;
        if (stake > balance) return Blocked.INSUFFICIENT_BALANCE;
        if (balance - stake + 2L * stake > maxBalance) return Blocked.BALANCE_LIMIT;
        if (-(long) netToday + stake > LOSS_LIMIT) return Blocked.DAILY_LOSS_LIMIT;
        return null;
    }

    public static boolean wins(int u) {
        if (u < 0 || u >= 100) throw new IllegalArgumentException("draw outside [0,100)");
        return u < WIN_BELOW;
    }

    /** The displayed acorn count in 1..10 whose parity matches the winning side; {@code pick} in [0,5). */
    public static int revealedCount(Guess guess, boolean win, int pick) {
        if (pick < 0 || pick >= 5) throw new IllegalArgumentException("pick outside [0,5)");
        boolean odd = (guess == Guess.ODD) == win;
        return odd ? 1 + 2 * pick : 2 + 2 * pick;
    }

    /** Close the day after a 3-loss streak or when the loss limit is reached. */
    public static Closed closeAfter(int netToday, int lossStreak) {
        if (lossStreak >= LOSS_STREAK) return Closed.LOSS_STREAK;
        if (-netToday >= LOSS_LIMIT) return Closed.LOSS_LIMIT;
        return null;
    }
}
