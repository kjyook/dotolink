package com.pinpop.myhome.domain;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class CurrentPeriodQuestPolicyTest {
    @Test void exactKstCutoffsDoNotAlterV42StoredDeadlinesOrLegacyPolicies() {
        for(var q:QuestPolicy.DAILY_WEEKLY) {
            String period="2026-10-26";
            Instant end=Instant.parse(q.weekly()?"2026-11-01T15:00:00Z":"2026-10-26T15:00:00Z");
            assertThat(QuestPolicy.effectiveClaimUntil(q,period)).isEqualTo(end);
            assertThat(QuestPolicy.claimUntil(q,period)).isEqualTo(Instant.parse(q.weekly()?"2026-11-08T15:00:00Z":"2026-10-27T15:00:00Z"));
            assertThat(QuestPolicy.claim(q.id(),period,"acorn-v1",q.goal(),false,end.minusNanos(1),100,AcornPolicy.Pending.NONE).amount()).isEqualTo(q.reward());
            assertThatThrownBy(()->QuestPolicy.claim(q.id(),period,"acorn-v1",q.goal(),false,end,100,AcornPolicy.Pending.NONE))
                .isInstanceOfSatisfying(HomeRuleViolation.class,e->assertThat(e.reason()).isEqualTo(HomeRuleViolation.Reason.QUEST_EXPIRED));
            assertThatThrownBy(()->QuestPolicy.claim(q.id(),period,"acorn-v1",q.goal(),false,Instant.parse("2026-10-25T14:59:59Z"),100,AcornPolicy.Pending.NONE))
                .isInstanceOfSatisfying(HomeRuleViolation.class,e->assertThat(e.reason()).isEqualTo(HomeRuleViolation.Reason.INVALID_REQUEST));
            assertThat(QuestPolicy.claim(q.id(),period,"acorn-v1",q.goal(),true,end.plusSeconds(86400),100,AcornPolicy.Pending.NONE).amount()).isZero();
        }
        for(var q:QuestPolicy.DEFINITIONS)assertThat(QuestPolicy.effectiveClaimUntil(q,q.weekly()?"2026-10-26":"once"))
            .isEqualTo(QuestPolicy.claimUntil(q,q.weekly()?"2026-10-26":"once"));
    }
}
