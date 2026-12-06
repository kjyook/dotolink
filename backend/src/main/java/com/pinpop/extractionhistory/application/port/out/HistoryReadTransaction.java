package com.pinpop.extractionhistory.application.port.out;

import java.util.function.LongFunction;

public interface HistoryReadTransaction {
    <T> T read(LongFunction<T> operation);

    final class Unavailable extends RuntimeException { }
}
