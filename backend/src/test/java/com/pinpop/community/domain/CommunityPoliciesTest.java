package com.pinpop.community.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CommunityPoliciesTest {
    @Test void postAndCommentBodiesFollowR4() {
        assertThat(CommunityText.post("  안녕\r\n하세요  ")).isEqualTo("안녕\n하세요");
        assertThat(CommunityText.post("é")).isEqualTo("é");
        assertThat(CommunityText.post("   ")).isNull();
        assertThat(CommunityText.post(null)).isNull();
        assertThat(CommunityText.post("가".repeat(1000))).hasSize(1000);
        assertThat(CommunityText.post("가".repeat(1001))).isNull();
        assertThat(CommunityText.post("😀".repeat(1000))).isNotNull();
        assertThat(CommunityText.post("a" + "\n".repeat(30) + "b")).isNotNull();
        assertThat(CommunityText.post("a" + "\n".repeat(31) + "b")).isNull();
        assertThat(CommunityText.post("tab\there")).isNull();
        assertThat(CommunityText.post("bom﻿")).isNull();
        assertThat(CommunityText.comment("가".repeat(300))).isNotNull();
        assertThat(CommunityText.comment("가".repeat(301))).isNull();
        assertThat(CommunityText.comment("a" + "\n".repeat(11) + "b")).isNull();
    }

    @Test void previewCutsAtCodePointsWithoutSplittingPairs() {
        String body = "😀".repeat(250);
        assertThat(CommunityText.preview(body).codePointCount(0, CommunityText.preview(body).length())).isEqualTo(200);
        assertThat(CommunityText.truncated(body)).isTrue();
        assertThat(CommunityText.preview("짧은 글")).isEqualTo("짧은 글");
        assertThat(CommunityText.truncated("짧은 글")).isFalse();
    }

    @Test void topicsAndCursorsAreClosed() {
        assertThat(CommunityTopic.parse("CAFE")).isEqualTo(CommunityTopic.CAFE);
        assertThat(CommunityTopic.parse("cafe")).isNull();
        var cursor = new FeedCursor(Instant.parse("2026-11-19T01:02:03.123456Z"), UUID.randomUUID());
        assertThat(FeedCursor.decode(cursor.encode())).isEqualTo(cursor);
        assertThat(FeedCursor.decode(null)).isNull();
        for (String bad : new String[] {"", "1", "01." + UUID.randomUUID(), "1." + UUID.randomUUID().toString().toUpperCase(), "-1." + UUID.randomUUID()})
            assertThatThrownBy(() -> FeedCursor.decode(bad)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void bestWeekStartsMondayMidnightKst() {
        var sundayNight = BestWeek.of(Instant.parse("2026-11-22T14:59:59.999999Z")); // Sun 23:59:59.999999 KST
        var mondayMidnight = BestWeek.of(Instant.parse("2026-11-22T15:00:00Z"));     // Mon 00:00 KST
        assertThat(sundayNight.weekKey()).hasToString("2026-11-16");
        assertThat(mondayMidnight.weekKey()).hasToString("2026-11-23");
        assertThat(mondayMidnight.start()).isEqualTo(Instant.parse("2026-11-22T15:00:00Z"));
        assertThat(mondayMidnight.end()).isEqualTo(Instant.parse("2026-11-29T15:00:00Z"));
    }

    @Test void rateLimitsReportTheWaitOfTheBindingWindow() {
        Instant now = Instant.parse("2026-11-19T00:00:00Z");
        assertThat(RateLimit.POST.retryAfterSeconds(now, 0, null, 0, null)).isZero();
        assertThat(RateLimit.POST.retryAfterSeconds(now, 1, now.minusSeconds(15), 1, now.minusSeconds(15))).isEqualTo(45);
        assertThat(RateLimit.POST.retryAfterSeconds(now, 0, null, 20, now.minusSeconds(86_000))).isEqualTo(400);
        assertThat(RateLimit.COMMENT.retryAfterSeconds(now, 1, now.minusMillis(9_500), 1, now.minusMillis(9_500))).isEqualTo(1);
        assertThat(RateLimit.COMMENT.retryAfterSeconds(now, 0, null, 199, now.minusSeconds(10))).isZero();
    }
}
