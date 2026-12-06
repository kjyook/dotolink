package com.pinpop.myhome.application.port.out;

import java.util.function.Supplier;

/** Each call commits an independent owner transaction; source recording never uses this port. */
public interface MyHomeUnitOfWork {
    <T> T transaction(Supplier<T> action);
}
