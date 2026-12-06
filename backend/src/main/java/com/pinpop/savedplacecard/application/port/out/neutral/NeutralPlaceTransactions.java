package com.pinpop.savedplacecard.application.port.out.neutral;

import java.util.function.Supplier;

/** Only the bootstrap adapter opens the existing JDBC transaction. */
public interface NeutralPlaceTransactions {
    <T> T write(long deadlineNanos,Supplier<T> work);
    <T> T read(long deadlineNanos,Supplier<T> work);
}
