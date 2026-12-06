package com.pinpop.placeresolution.application.port.out.lookup;

/** Framework-independent signal checked immediately before the provider request is dispatched. */
@FunctionalInterface
public interface CancellationSignal {

	boolean isCancelled();
}
