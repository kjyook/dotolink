package com.pinpop.myhome.domain;

import java.util.List;

/** One free ticket per KST day plus the day's first eligible SAVE and VISIT event; draw in [0,1000). */
public final class ScratchPrizePolicy {
    public enum Source { DAILY, SAVE, VISIT }
    public static final List<Integer> PRIZES = List.of(0, 5, 10, 30, 100);
    public static final int DRAW_BOUND = 1000;

    private ScratchPrizePolicy() {}

    public static int prize(int u) {
        if (u < 0 || u >= DRAW_BOUND) throw new IllegalArgumentException("draw outside [0,1000)");
        if (u < 450) return 0;
        if (u < 800) return 5;
        if (u < 950) return 10;
        if (u < 995) return 30;
        return 100;
    }
}
