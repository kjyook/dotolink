package com.pinpop.support.application.port.in;

import java.util.function.BooleanSupplier;

/** A bounded scheduler cycle; registration and timers belong to bootstrap. */
public interface SupportDeliveryUseCase {
    record Cycle(int selected, int attempted, boolean leader) {}
    Cycle tick(BooleanSupplier active);
    final class Unavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public Unavailable() { super("support delivery unavailable", null, false, false); }
    }
}
