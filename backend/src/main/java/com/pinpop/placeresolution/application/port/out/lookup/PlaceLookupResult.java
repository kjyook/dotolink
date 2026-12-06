package com.pinpop.placeresolution.application.port.out.lookup;

import java.util.Objects;

/** Typed result of one adapter invocation. */
public sealed interface PlaceLookupResult {

	/** The complete query exceeded the byte contract, so no provider call was attempted. */
	record TooLarge() implements PlaceLookupResult { }

	record QueryRejected() implements PlaceLookupResult {
	}

	/** One bounded provider response whose ordered documents are ready for region selection. */
	record Delivered(PlaceLookupDelivery delivery) implements PlaceLookupResult {

		public Delivered {
			Objects.requireNonNull(delivery, "delivery");
		}
	}

    /** Coordinates are address observations, never a place identity or proof. */
    record AddressDelivered(java.util.List<AddressLocation> locations) implements PlaceLookupResult {
        public AddressDelivered { locations = java.util.List.copyOf(locations); }
        @Override public String toString() { return "AddressDelivered[redacted]"; }
    }
    record AddressLocation(String address, String longitude, String latitude, String buildingName,int rank) {
        public AddressLocation(String address,String longitude,String latitude) {this(address,longitude,latitude,null,1);}
        @Override public String toString() { return "AddressLocation[redacted]"; }
    }
	/** A dispatched or cancelled attempt that returned no document list. */
	record Failed(PlaceLookupFailure failure) implements PlaceLookupResult {

		public Failed {
			Objects.requireNonNull(failure, "failure");
		}
	}
}
