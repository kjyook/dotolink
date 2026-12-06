package com.pinpop.extractionjob.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

/** W4 takes the exclusive counterpart before any owner/device/job locks. */
final class NaverJobEpochFence {
    private NaverJobEpochFence() { }
    static void shared(JdbcClient jdbc) {
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((row,n)->true).single();
    }
}
