package com.pinpop.placeresolution.application.service;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import com.pinpop.placeresolution.application.port.in.PlaceSelectionProofAdmission;

/** Composition is provider-free but still has bounded memory, account rate, and concurrency. */
public final class BoundedPlaceSelectionProofAdmission implements PlaceSelectionProofAdmission {
    private static final long WINDOW = 60_000_000_000L;
    private final Map<UUID, Entry> entries = new HashMap<>();
    private final LongSupplier time;
    public BoundedPlaceSelectionProofAdmission() { this(System::nanoTime); }
    public BoundedPlaceSelectionProofAdmission(LongSupplier time) { this.time = time; }
    @Override public synchronized Lease acquire(UUID ownerId) {
        long now = time.getAsLong();
        entries.entrySet().removeIf(entry -> !entry.getValue().active && now - entry.getValue().started >= WINDOW);
        Entry entry = entries.get(ownerId);
        if (entry == null) {
            if (entries.size() >= 10000) throw new Rejected(true);
            entry = new Entry(now); entries.put(ownerId, entry);
        }
        if (entry.active || entry.count >= 30) throw new Rejected(false);
        entry.active = true; entry.count++;
        Entry held = entry;
        return new Lease() {
            private boolean closed;
            @Override public void close() {
                synchronized (BoundedPlaceSelectionProofAdmission.this) {
                    if (!closed) { closed = true; held.active = false; }
                }
            }
        };
    }
    private static final class Entry {
        private final long started; private int count; private boolean active;
        private Entry(long started) { this.started = started; }
    }
}
