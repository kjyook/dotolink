package com.pinpop.auth.application.port.out.persistence;

import java.util.function.Supplier;

/** Framework-free required-transaction boundary used by auth application orchestration. */
public interface AuthTransactionPort {

	<T> T required(Supplier<T> action);

	void required(Runnable action);

}
