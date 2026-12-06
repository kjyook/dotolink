package com.pinpop.community.application.port.out;

import java.util.function.Supplier;

/** Bootstrap-owned short READ COMMITTED transactions; unexpected failures become TEMPORARILY_UNAVAILABLE. */
public interface CommunityTransactions {
    <T> T write(Supplier<T> work);
    <T> T read(Supplier<T> work);
}
