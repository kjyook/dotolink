package com.pinpop.placeresolution.application.port.in;
import java.util.UUID;
public interface PlaceSelectionProofAdmission {
    Lease acquire(UUID ownerId);
    interface Lease extends AutoCloseable { @Override void close(); }
    final class Rejected extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean capacity;
        public Rejected(boolean capacity) { this.capacity = capacity; }
        public boolean capacity() { return capacity; }
    }
}
