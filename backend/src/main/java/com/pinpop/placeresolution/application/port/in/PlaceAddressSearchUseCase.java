package com.pinpop.placeresolution.application.port.in;

import java.util.List;
import java.util.UUID;
import com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase.Code;

/** Explicit geocoding. No place identity or selection proof is issued. */
public interface PlaceAddressSearchUseCase {
    boolean available();
    Result search(Command command);
    record Command(UUID ownerId, String normalizedUrl, String address, long deadlineNanos,
            java.util.function.BooleanSupplier cancellation) {
        @Override public String toString() { return "AddressSearchCommand[redacted]"; }
    }
    sealed interface Result permits Response, Rejected { }
    record Response(String schemaVersion, UUID searchId, String status, List<Location> locations) implements Result {
        public Response { locations = List.copyOf(locations); }
        @Override public String toString() { return "AddressSearchResponse[redacted]"; }
    }
    record Location(String locationId, String address, String longitude, String latitude) {
        @Override public String toString() { return "AddressSearchLocation[redacted]"; }
    }
    record Rejected(Code code) implements Result { }
}
