package com.pinpop.community.domain;

import java.time.Duration;

/** R16: deleted and removed content 30 days, operator audit 1 year, idempotency records 7 days; 500 rows per run. */
public final class RetentionPolicy {
    public static final Duration CONTENT = Duration.ofDays(30);
    public static final Duration AUDIT = Duration.ofDays(365);
    public static final Duration REQUESTS = Duration.ofDays(7);
    public static final int BATCH = 500;

    private RetentionPolicy() {}
}
