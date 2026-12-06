package com.pinpop.myhome.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Weekly tier league: 30-member groups, proportional promotion/demotion and post-move tier rewards. */
public final class LeaguePolicy {
    public enum Tier { SPROUT, LEAF, BRANCH, ACORN, GOLDEN_ACORN, OAK }
    public enum Outcome { PROMOTED, STAYED, DEMOTED }
    public static final int GROUP_SIZE = 30;
    public static final int OPEN_GROUP_CANDIDATES = 8;
    public static final int SAVE_BONUS = 20;
    public static final int VISIT_BONUS = 40;
    public static final int PROMOTION_BONUS = 10;
    public static final Duration SETTLEMENT_DELAY = Duration.ofMinutes(15);

    public record Standing(UUID owner, int points, Instant reachedAt, Instant joinedAt) {}
    public record Settled(UUID owner, int points, int rank, Outcome outcome, Tier newTier, int reward) {}

    private LeaguePolicy() {}

    public static int reward(Tier tier) {
        return switch (tier) { case SPROUT -> 10; case LEAF -> 20; case BRANCH -> 35; case ACORN -> 50; case GOLDEN_ACORN -> 80; case OAK -> 120; };
    }

    /** Points DESC, the time the final points were reached ASC (none last), then join order. */
    public static final Comparator<Standing> ORDER = Comparator.comparingInt(Standing::points).reversed()
        .thenComparing(Standing::reachedAt, Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparing(Standing::joinedAt).thenComparing(Standing::owner);

    /** Rank every member; only members with points move or receive a reward. */
    public static List<Settled> settle(Tier tier, List<Standing> members) {
        var ordered = new ArrayList<>(members);
        ordered.sort(ORDER);
        int scoring = (int) ordered.stream().filter(member -> member.points() > 0).count();
        int promote = tier == Tier.OAK ? 0 : 7 * scoring / 30;
        int demote = tier == Tier.SPROUT ? 0 : Math.min(5 * scoring / 30, scoring - promote);
        var result = new ArrayList<Settled>();
        for (int index = 0; index < ordered.size(); index++) {
            var member = ordered.get(index);
            if (member.points() <= 0) {
                result.add(new Settled(member.owner(), 0, index + 1, Outcome.STAYED, tier, 0));
                continue;
            }
            Outcome outcome = index < promote ? Outcome.PROMOTED : index >= scoring - demote ? Outcome.DEMOTED : Outcome.STAYED;
            Tier next = switch (outcome) {
                case PROMOTED -> Tier.values()[tier.ordinal() + 1];
                case DEMOTED -> Tier.values()[tier.ordinal() - 1];
                case STAYED -> tier;
            };
            int reward = reward(next) + (outcome == Outcome.PROMOTED ? PROMOTION_BONUS : 0);
            result.add(new Settled(member.owner(), member.points(), index + 1, outcome, next, reward));
        }
        return List.copyOf(result);
    }
}
