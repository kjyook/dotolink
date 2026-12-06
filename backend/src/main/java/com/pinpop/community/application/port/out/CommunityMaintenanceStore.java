package com.pinpop.community.application.port.out;

import java.time.Instant;

/** Retention deletes removing at most {@code limit} rows each; content candidates are claimed with {@code FOR UPDATE SKIP LOCKED}. */
public interface CommunityMaintenanceStore {
    Instant now();

    /** Transaction-scoped single-instance guard. */
    boolean tryLock();

    int purgePosts(Instant cutoff, int limit);

    int purgeComments(Instant cutoff, int limit);

    int purgeAudit(Instant cutoff, int limit);

    int purgeRequests(Instant cutoff, int limit);
}
