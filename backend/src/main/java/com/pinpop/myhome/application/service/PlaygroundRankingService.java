package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.PlaygroundModels;
import com.pinpop.myhome.application.port.in.PlaygroundRankingUseCase;
import com.pinpop.myhome.application.port.out.PlaygroundRankingStore;
import com.pinpop.myhome.application.port.out.MyHomeUnitOfWork;
import com.pinpop.myhome.application.port.out.PlaygroundStore;
import com.pinpop.myhome.domain.LeaguePolicy;
import com.pinpop.myhome.domain.PlaygroundDisplayNames;
import com.pinpop.myhome.domain.PlaygroundRules;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.function.LongSupplier;

/**
 * Public rank = 1 + visible owners strictly ahead, so private owners never move anyone else. Top rows are
 * cached per instance for 60 seconds; the caller's own row and rank are computed per request.
 */
public final class PlaygroundRankingService implements PlaygroundRankingUseCase {
    public static final int ROWS = 50;
    static final Duration TTL = Duration.ofSeconds(60);
    private final PlaygroundRankingStore rankings;
    private final PlaygroundStore store;
    private final MyHomeUnitOfWork transactions;
    private final LongSupplier nanos;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(long expiresAtNanos, List<PlaygroundRankingStore.Entry> rows) {}
    private record LeagueView(List<LeaguePolicy.Standing> ordered, Map<UUID, PlaygroundRankingStore.Member> members) {}
    private record CachedLeague(long expiresAtNanos, LeagueView view) {}
    private final Map<UUID, CachedLeague> leagues = new ConcurrentHashMap<>();

    public PlaygroundRankingService(PlaygroundRankingStore rankings, PlaygroundStore store, MyHomeUnitOfWork transactions, LongSupplier nanos) {
        this.rankings = rankings; this.store = store; this.transactions = transactions; this.nanos = nanos;
    }

    @Override public PlaygroundModels.Ranking ranking(UUID owner, Board board) {
        Objects.requireNonNull(owner);
        return transactions.transaction(() -> {
            Instant now = store.now();
            LocalDate week = PlaygroundRules.week(now);
            return switch (board) {
                case LEAGUE -> league(owner, week);
                case TEN_WEEK -> metric(owner, board, PlaygroundRankingStore.Metric.TEN_WEEK, week, week);
                case TEN_LAST_WEEK -> metric(owner, board, PlaygroundRankingStore.Metric.TEN_WEEK, week.minusWeeks(1), week.minusWeeks(1));
                case TEN_ALL_TIME -> metric(owner, board, PlaygroundRankingStore.Metric.TEN_ALL_TIME, null, null);
                case RICH_WEEK -> metric(owner, board, PlaygroundRankingStore.Metric.RICH, week, week);
                case RICH_TOTAL -> metric(owner, board, PlaygroundRankingStore.Metric.RICH, null, null);
            };
        });
    }

    private PlaygroundModels.Ranking metric(UUID owner, Board board, PlaygroundRankingStore.Metric metric, LocalDate period, LocalDate key) {
        var top = cached(board + ":" + period, () -> rankings.top(metric, period, ROWS));
        var rows = new ArrayList<PlaygroundModels.RankingRow>();
        for (int index = 0; index < top.size(); index++) {
            var entry = top.get(index);
            int rank = index;
            while (rank > 0 && top.get(rank - 1).value() == entry.value() && top.get(rank - 1).at().equals(entry.at())) rank--;
            rows.add(new PlaygroundModels.RankingRow(rank + 1, entry.displayName(), entry.bodyId(), entry.outfitId(), entry.value(), false,
                entry.owner().equals(owner)));
        }
        var own = rankings.own(metric, period, owner).orElse(null);
        Integer meRank = own == null ? null : Math.toIntExact(1 + rankings.visibleAhead(metric, period, owner, own.value(), own.at()));
        return new PlaygroundModels.Ranking(board.name(), key, rows, meRank, own == null ? null : own.value(), own != null && !own.visible());
    }

    /**
     * Every group member is listed (private ones anonymized); rows and {@code me} use the R16 public rank, so a
     * private member never moves anyone else's rank. Standings are cached per group for 60 seconds.
     */
    private PlaygroundModels.Ranking league(UUID owner, LocalDate week) {
        var group = rankings.groupOf(owner, week).orElse(null);
        if (group == null) return new PlaygroundModels.Ranking(Board.LEAGUE.name(), week, List.of(), null, null, false);
        var view = leagueView(group, week);
        // A member who joined after the cached snapshot always sees their own row immediately.
        if (view.ordered().stream().noneMatch(standing -> standing.owner().equals(owner))) {
            leagues.remove(group);
            view = leagueView(group, week);
        }
        var visible = new java.util.HashSet<UUID>();
        view.members().values().forEach(member -> { if (member.visible()) visible.add(member.owner()); });
        int[] ranks = LeagueRanks.ranks(view.ordered(), visible);
        var rows = new ArrayList<PlaygroundModels.RankingRow>();
        Integer meRank = null;
        Long meValue = null;
        boolean hidden = false;
        for (int index = 0; index < view.ordered().size(); index++) {
            var standing = view.ordered().get(index);
            var member = view.members().get(standing.owner());
            if (member == null) continue;
            boolean me = standing.owner().equals(owner);
            boolean anonymous = !member.visible();
            if (me) { meRank = ranks[index]; meValue = (long) standing.points(); hidden = anonymous; }
            rows.add(new PlaygroundModels.RankingRow(ranks[index], anonymous && !me ? PlaygroundDisplayNames.ANONYMOUS : member.displayName(),
                anonymous ? null : member.bodyId(), anonymous ? null : member.outfitId(), standing.points(), anonymous, me));
        }
        return new PlaygroundModels.Ranking(Board.LEAGUE.name(), week, rows, meRank, meValue, hidden);
    }

    private LeagueView leagueView(UUID group, LocalDate week) {
        long now = nanos.getAsLong();
        var hit = leagues.get(group);
        if (hit != null && hit.expiresAtNanos() - now > 0) return hit.view();
        var standings = new ArrayList<>(store.standings(group, week));
        standings.sort(LeaguePolicy.ORDER);
        var members = new HashMap<UUID, PlaygroundRankingStore.Member>();
        for (var member : rankings.groupMembers(group)) members.put(member.owner(), member);
        var view = new LeagueView(List.copyOf(standings), Map.copyOf(members));
        if (leagues.size() > 256) leagues.clear();
        leagues.put(group, new CachedLeague(now + TTL.toNanos(), view));
        return view;
    }

    private List<PlaygroundRankingStore.Entry> cached(String key, Supplier<List<PlaygroundRankingStore.Entry>> load) {
        long now = nanos.getAsLong();
        var hit = cache.get(key);
        if (hit != null && hit.expiresAtNanos() - now > 0) return hit.rows();
        var rows = List.copyOf(load.get());
        if (cache.size() > 64) cache.clear();
        cache.put(key, new Cached(now + TTL.toNanos(), rows));
        return rows;
    }
}
