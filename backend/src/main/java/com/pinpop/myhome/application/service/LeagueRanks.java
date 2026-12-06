package com.pinpop.myhome.application.service;

import com.pinpop.myhome.domain.LeaguePolicy;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * R16 public league rank: 1 + visible members strictly ahead in the R14 order. The order is total (points,
 * reach time, join time, owner), so "strictly ahead" is "earlier in the list". Private members are still
 * listed (anonymized) but never move anyone else's rank. Settlement keeps its own positional final_rank (R15).
 */
final class LeagueRanks {
    private LeagueRanks() {}

    /** Ranks for {@code ordered} (already sorted by {@link LeaguePolicy#ORDER}), aligned by index. */
    static int[] ranks(List<LeaguePolicy.Standing> ordered, Set<UUID> visible) {
        int[] ranks = new int[ordered.size()];
        int visibleAhead = 0;
        for (int index = 0; index < ordered.size(); index++) {
            ranks[index] = 1 + visibleAhead;
            if (visible.contains(ordered.get(index).owner())) visibleAhead++;
        }
        return ranks;
    }
}
