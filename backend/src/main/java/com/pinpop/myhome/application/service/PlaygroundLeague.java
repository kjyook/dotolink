package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.PlaygroundModels;
import com.pinpop.myhome.application.port.out.PlaygroundStore;
import com.pinpop.myhome.domain.LeaguePolicy;
import com.pinpop.myhome.domain.PlaygroundRules;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.IntUnaryOperator;

/** Weekly league membership on the first playground request of a week; the caller holds the owner lock. */
final class PlaygroundLeague {
    private static final int JOIN_ATTEMPTS = 4;
    private final PlaygroundStore store;
    private final IntUnaryOperator random;

    PlaygroundLeague(PlaygroundStore store, IntUnaryOperator random) { this.store = store; this.random = random; }

    /**
     * Joins this week's group unless already joined or the previous group is still settling. The tier comes
     * from the settled prior membership (its {@code new_tier} commits together with {@code settled_at}), so a
     * profile tier read before a concurrent settlement can never place the owner in a stale tier.
     */
    void join(UUID owner, LeaguePolicy.Tier profileTier, Instant now) {
        var week = PlaygroundRules.week(now);
        if (store.member(owner, week).isPresent()) return;
        var prior = store.latestPriorMember(owner, week).orElse(null);
        if (prior != null && !prior.groupSettled()) return;
        var tier = prior != null && prior.newTier() != null ? prior.newTier() : profileTier;
        for (int attempt = 0; attempt < JOIN_ATTEMPTS; attempt++) {
            var candidates = new ArrayList<>(store.openGroups(week, tier, LeaguePolicy.OPEN_GROUP_CANDIDATES));
            while (!candidates.isEmpty()) {
                UUID group = candidates.remove(random.applyAsInt(candidates.size()));
                if (store.claimSeat(group)) { store.join(owner, week, group, tier); return; }
            }
            UUID created = store.createGroup(week, tier);
            if (store.claimSeat(created)) { store.join(owner, week, created, tier); return; }
        }
        throw new IllegalStateException("league join contention");
    }

    PlaygroundModels.League summary(UUID owner, LeaguePolicy.Tier tier, Instant now) {
        join(owner, tier, now);
        var settled = store.latestPriorMember(owner, PlaygroundRules.week(now)).filter(PlaygroundStore.Member::groupSettled)
            .map(PlaygroundStore.Member::newTier).orElse(null);
        if (settled != null) tier = settled;
        var week = PlaygroundRules.week(now);
        var prior = store.latestPriorMember(owner, week).orElse(null);
        var celebration = prior != null && prior.finalPoints() != null && prior.finalPoints() > 0 && prior.creditStatus() != null
                && prior.celebratedAt() == null
            ? new PlaygroundModels.Celebration(prior.week(), prior.tier().name(), prior.newTier().name(), prior.outcome(), prior.finalRank(),
                prior.reward(), prior.creditStatus())
            : null;
        var member = store.member(owner, week).orElse(null);
        if (member == null) return new PlaygroundModels.League(tier.name(), week, 0, null, 0, "SETTLING", celebration);
        var standings = new ArrayList<>(store.standings(member.groupId(), week));
        standings.sort(LeaguePolicy.ORDER);
        int[] ranks = LeagueRanks.ranks(standings, store.visibleMembers(member.groupId()));
        int points = 0;
        Integer rank = null;
        for (int index = 0; index < standings.size(); index++) if (standings.get(index).owner().equals(owner)) {
            points = standings.get(index).points();
            rank = ranks[index];
        }
        return new PlaygroundModels.League(member.tier().name(), week, points, rank, standings.size(), "ACTIVE", celebration);
    }
}
