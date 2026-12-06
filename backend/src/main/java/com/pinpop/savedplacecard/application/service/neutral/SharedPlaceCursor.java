package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Opaque attachable-list cursor {@code <epochMicros>.<cardId>} over (last_saved_at desc, card id desc). */
final class SharedPlaceCursor {
    private static final String FORMAT = "(0|[1-9][0-9]{0,17})\\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})";

    record Position(Instant savedAt, UUID cardId) { }

    private SharedPlaceCursor() {}

    static String encode(Instant savedAt, UUID cardId) {
        return ChronoUnit.MICROS.between(Instant.EPOCH, savedAt) + "." + cardId;
    }

    static Position decode(String cursor) {
        if (cursor == null) return null;
        if (!cursor.matches(FORMAT)) throw new SharedPlaceUseCase.Rejected(SharedPlaceUseCase.Code.REQUEST_INVALID);
        int dot = cursor.indexOf('.');
        long micros = Long.parseLong(cursor.substring(0, dot));
        return new Position(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), UUID.fromString(cursor.substring(dot + 1)));
    }
}
