package com.pinpop.savedplacecard.application.port.out.query.libraryv2;

import java.util.function.Supplier;

/** Applies one read-only repeatable-read, two-second transaction around one work callback. */
public interface SavedPlaceLibraryReadTransactionPort {

	<T> T read(Supplier<T> work);
}
