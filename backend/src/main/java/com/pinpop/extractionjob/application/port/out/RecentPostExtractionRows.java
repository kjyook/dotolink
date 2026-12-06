package com.pinpop.extractionjob.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface RecentPostExtractionRows {
    List<Row> list(UUID owner, UUID epoch, boolean includeTikTok, Position after, int limit);

    void requireResultRights(UUID owner, UUID epoch, boolean includeTikTok, UUID job);

    record Position(Instant time, UUID id) { }

    record Row(Position position, String state, String platform) { }
}
