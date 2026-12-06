package com.pinpop.opsobservability.application.service;

import java.util.Map;
import java.util.Set;

/** Only closed application labels; scrape configuration owns environment/service/instance. */
public final class HttpSliSchema {
    public static final String TIMER = "pinpop.http.sli.duration";
    public static final Set<String> GROUPS = Set.of("fast_read", "fast_write", "auth_session",
        "auth_provider", "sync_extract", "async_admission", "other", "unmatched");
    public static final Set<String> RESULTS = Set.of("good", "bad", "excluded");

    private HttpSliSchema() { }

    public static boolean accepts(Map<String, String> tags) {
        return tags.keySet().equals(Set.of("group", "result"))
            && GROUPS.contains(tags.get("group")) && RESULTS.contains(tags.get("result"));
    }
}
