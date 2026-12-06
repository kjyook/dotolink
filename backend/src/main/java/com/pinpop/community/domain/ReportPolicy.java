package com.pinpop.community.domain;

import java.time.Duration;

/** R14 and R17: three distinct open reporters hide a post or comment; a reporter may file 30 reports per 24 hours. */
public final class ReportPolicy {
    public static final int HIDE_THRESHOLD = 3;
    public static final int DAILY_MAX = 30;
    public static final Duration DAY = Duration.ofHours(24);
    public static final int BLOCK_LIMIT = 500;

    private ReportPolicy() {}
}
