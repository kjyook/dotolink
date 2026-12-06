package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class BaselineSummaryTest {
    @Test
    void twoRepeatsHaveTheSameDenominatorAndDoNotCountFailureAsSuccess() {
        var fixture = List.of(
                new BaselineSummary.Sample(true, BaselineSummary.Outcome.READY, 21L, 1, true, false),
                new BaselineSummary.Sample(true, BaselineSummary.Outcome.READY, 28L, 1, true, true),
                new BaselineSummary.Sample(true, BaselineSummary.Outcome.READY, 31L, 1, false, false),
                new BaselineSummary.Sample(true, BaselineSummary.Outcome.READY, 900_001L, 1, true, false),
                new BaselineSummary.Sample(true, BaselineSummary.Outcome.FAILED, 36L, 0, false, false),
                new BaselineSummary.Sample(true, BaselineSummary.Outcome.UNKNOWN, 40L, 0, false, false),
                new BaselineSummary.Sample(true, BaselineSummary.Outcome.REJECTED, null, 0, false, false),
                new BaselineSummary.Sample(false, BaselineSummary.Outcome.READY, 21L, 1, true, false));
        var first = BaselineSummary.summarize(fixture);
        var second = BaselineSummary.summarize(fixture);
        assertThat(second).isEqualTo(first);
        assertThat(first.offeredNew()).isEqualTo(7);
        assertThat(first.validReady()).isEqualTo(2);
        assertThat(first.partialValidReady()).isEqualTo(1);
        assertThat(first.validReadyRatio()).isEqualTo(2.0 / 7);
        assertThat(first.rejected()).isEqualTo(1);
        assertThat(first.failed()).isEqualTo(1);
        assertThat(first.unknown()).isEqualTo(1);
        assertThat(first.terminal()).isEqualTo(6);
        assertThat(first.observedP95Millis()).isEqualTo(900_001);
    }
}
