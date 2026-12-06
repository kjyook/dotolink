package com.pinpop.myhome.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class PlaygroundPolicyTest {
    @Test void scratchBandsHaveExactBoundariesAndExpectation() {
        assertThat(List.of(0, 449, 450, 799, 800, 949, 950, 994, 995, 999).stream().map(ScratchPrizePolicy::prize).toList())
            .containsExactly(0, 0, 5, 5, 10, 10, 30, 30, 100, 100);
        assertThat(IntStream.range(0, 1000).map(ScratchPrizePolicy::prize).sum()).isEqualTo(5100);
        assertThatThrownBy(() -> ScratchPrizePolicy.prize(1000)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScratchPrizePolicy.prize(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void oddEvenAdmissionFollowsTheDeclaredOrder() {
        long max = AcornPolicy.MAX_BALANCE;
        assertThat(OddEvenPolicy.admission(true, 0, 5, -60, max)).isEqualTo(OddEvenPolicy.Blocked.ODD_EVEN_CLOSED);
        assertThat(OddEvenPolicy.admission(false, 4, 5, -60, max)).isEqualTo(OddEvenPolicy.Blocked.INSUFFICIENT_BALANCE);
        assertThat(OddEvenPolicy.admission(false, max - 4, 5, -60, max)).isEqualTo(OddEvenPolicy.Blocked.BALANCE_LIMIT);
        assertThat(OddEvenPolicy.admission(false, 100, 10, -55, max)).isEqualTo(OddEvenPolicy.Blocked.DAILY_LOSS_LIMIT);
        assertThat(OddEvenPolicy.admission(false, 100, 5, -55, max)).isNull();
        // playground-v2 has no profit cap: a day far above the old 30 still admits rounds.
        assertThat(OddEvenPolicy.admission(false, 1_000, 20, 500, max)).isNull();
        assertThat(OddEvenPolicy.admission(false, 100, 20, -20, max)).isNull();
        assertThat(OddEvenPolicy.wins(48)).isTrue();
        assertThat(OddEvenPolicy.wins(49)).isFalse();
        assertThat(OddEvenPolicy.closeAfter(-15, 3)).isEqualTo(OddEvenPolicy.Closed.LOSS_STREAK);
        assertThat(OddEvenPolicy.closeAfter(-60, 1)).isEqualTo(OddEvenPolicy.Closed.LOSS_LIMIT);
        assertThat(OddEvenPolicy.closeAfter(-59, 2)).isNull();
        for (int pick = 0; pick < 5; pick++) {
            assertThat(OddEvenPolicy.revealedCount(OddEvenPolicy.Guess.ODD, true, pick) % 2).isEqualTo(1);
            assertThat(OddEvenPolicy.revealedCount(OddEvenPolicy.Guess.ODD, false, pick) % 2).isEqualTo(0);
            assertThat(OddEvenPolicy.revealedCount(OddEvenPolicy.Guess.EVEN, true, pick)).isBetween(2, 10);
        }
    }

    @Test void tenRewardIsUncappedAndEarnedTodayIsInformational() {
        assertThat(PlaygroundRules.tenReward(149)).isEqualTo(9);
        assertThat(PlaygroundRules.tenReward(600)).isEqualTo(40);
        assertThat(PlaygroundRules.tenReward(100_000)).isEqualTo(6_666);
        assertThatThrownBy(() -> PlaygroundRules.tenReward(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(PlaygroundRules.earnedToday(10, -5)).isEqualTo(10);
        assertThat(PlaygroundRules.earnedToday(40, 500)).isEqualTo(540);
        assertThatThrownBy(() -> PlaygroundRules.earnedToday(0, -61)).isInstanceOf(IllegalArgumentException.class);
        assertThat(PlaygroundRules.week(LocalDate.parse("2026-11-22"))).isEqualTo(LocalDate.parse("2026-11-16"));
        assertThat(PlaygroundRules.day(Instant.parse("2026-11-16T14:59:59Z"))).isEqualTo(LocalDate.parse("2026-11-16"));
        assertThat(PlaygroundRules.day(Instant.parse("2026-11-16T15:00:00Z"))).isEqualTo(LocalDate.parse("2026-11-17"));
    }

    @Test void leagueMovesProportionallyAndRewardsThePostMoveTier() {
        Instant base = Instant.parse("2026-11-16T00:00:00Z");
        var members = new ArrayList<LeaguePolicy.Standing>();
        for (int i = 0; i < 30; i++) members.add(new LeaguePolicy.Standing(new UUID(0, i), i < 28 ? 1000 - i : 0, base.plusSeconds(i), base));
        var result = LeaguePolicy.settle(LeaguePolicy.Tier.LEAF, members);
        assertThat(result.stream().filter(r -> r.outcome() == LeaguePolicy.Outcome.PROMOTED).count()).isEqualTo(6); // floor(7*28/30)
        assertThat(result.stream().filter(r -> r.outcome() == LeaguePolicy.Outcome.DEMOTED).count()).isEqualTo(4); // floor(5*28/30)
        assertThat(result.get(0)).isEqualTo(new LeaguePolicy.Settled(new UUID(0, 0), 1000, 1, LeaguePolicy.Outcome.PROMOTED, LeaguePolicy.Tier.BRANCH, 45));
        assertThat(result.get(27).outcome()).isEqualTo(LeaguePolicy.Outcome.DEMOTED);
        assertThat(result.get(27).reward()).isEqualTo(10);
        assertThat(result.get(28)).isEqualTo(new LeaguePolicy.Settled(new UUID(0, 28), 0, 29, LeaguePolicy.Outcome.STAYED, LeaguePolicy.Tier.LEAF, 0));
        var sprout = LeaguePolicy.settle(LeaguePolicy.Tier.SPROUT, members);
        assertThat(sprout.stream().noneMatch(r -> r.outcome() == LeaguePolicy.Outcome.DEMOTED)).isTrue();
        var oak = LeaguePolicy.settle(LeaguePolicy.Tier.OAK, members);
        assertThat(oak.stream().noneMatch(r -> r.outcome() == LeaguePolicy.Outcome.PROMOTED)).isTrue();
        assertThat(oak.get(0).reward()).isEqualTo(120);
    }

    @Test void leagueTiesBreakOnReachTimeThenJoinOrder() {
        Instant base = Instant.parse("2026-11-16T00:00:00Z");
        var late = new LeaguePolicy.Standing(new UUID(0, 1), 50, base.plusSeconds(10), base);
        var early = new LeaguePolicy.Standing(new UUID(0, 2), 50, base.plusSeconds(5), base.plusSeconds(1));
        var joinedFirst = new LeaguePolicy.Standing(new UUID(0, 3), 50, base.plusSeconds(5), base);
        var result = LeaguePolicy.settle(LeaguePolicy.Tier.SPROUT, List.of(late, early, joinedFirst));
        assertThat(result.stream().map(LeaguePolicy.Settled::owner).toList()).containsExactly(new UUID(0, 3), new UUID(0, 2), new UUID(0, 1));
    }

    @Test void pseudonymsAreBoundedAndNeverEmpty() {
        for (int adjective = 0; adjective < 16; adjective++) for (int animal = 0; animal < 12; animal++) {
            String name = PlaygroundDisplayNames.name(adjective, animal, 9999);
            assertThat(name.codePointCount(0, name.length())).isBetween(1, 24);
            assertThat(name).endsWith("#9999");
        }
        assertThat(PlaygroundDisplayNames.name(0, 0, 7)).isEqualTo("졸린 다람쥐 #0007");
    }
}
