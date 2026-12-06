package com.pinpop.placeresolution.application.port.out.lookup;

import java.math.BigDecimal;
import java.net.URI;
import java.util.Objects;

/**
 * One locally validated provider document, before region matching or candidate identifiers.
 * Every value comes from this document alone; empty optional strings have already become null.
 */
public record PlaceObservation(
		String providerCode,
		String providerPlaceId,
		String placeName,
		String categoryName,
		String categoryGroupCode,
		String categoryGroupName,
		String phone,
		String addressName,
		String roadAddressName,
		BigDecimal longitude,
		BigDecimal latitude,
		URI placeUrl,
		int providerRank) {

	public PlaceObservation {
		PlaceLookupContract.requireProviderCode(providerCode);
		PlaceLookupContract.requireProviderPlaceId(providerPlaceId);
		if (!PlaceLookupContract.isNonblank(placeName)) {
			throw new IllegalArgumentException("placeName must be nonblank");
		}
		PlaceLookupContract.requireWellFormedUnicode(placeName, "placeName");
		requireOptionalNonblank(categoryName, "categoryName");
		requireOptionalNonblank(categoryGroupCode, "categoryGroupCode");
		requireOptionalNonblank(categoryGroupName, "categoryGroupName");
		requireOptionalNonblank(phone, "phone");
		requireOptionalNonblank(addressName, "addressName");
		requireOptionalNonblank(roadAddressName, "roadAddressName");
		if (addressName == null && roadAddressName == null) {
			throw new IllegalArgumentException("at least one address must be present");
		}
		Objects.requireNonNull(longitude, "longitude");
		Objects.requireNonNull(latitude, "latitude");
		if (longitude.compareTo(BigDecimal.valueOf(-180)) < 0
				|| longitude.compareTo(BigDecimal.valueOf(180)) > 0) {
			throw new IllegalArgumentException("longitude must be in [-180, 180]");
		}
		if (latitude.compareTo(BigDecimal.valueOf(-90)) < 0
				|| latitude.compareTo(BigDecimal.valueOf(90)) > 0) {
			throw new IllegalArgumentException("latitude must be in [-90, 90]");
		}
		Objects.requireNonNull(placeUrl, "placeUrl");
		if (!placeUrl.isAbsolute()
				|| !"https".equals(placeUrl.getScheme())
				|| placeUrl.getRawUserInfo() != null
				|| placeUrl.getPort() != -1
				|| placeUrl.getRawQuery() != null
				|| placeUrl.getRawFragment() != null) {
			throw new IllegalArgumentException("placeUrl must be an absolute canonical HTTPS URL");
		}
		if (providerRank < 1 || providerRank > PlaceLookupContract.MAX_DOCUMENTS) {
			throw new IllegalArgumentException("providerRank must be in [1, 5]");
		}
	}

	private static void requireOptionalNonblank(String value, String field) {
		if (value != null && value.isBlank()) {
			throw new IllegalArgumentException(field + " must be null or nonblank");
		}
		if (value != null) {
			PlaceLookupContract.requireWellFormedUnicode(value, field);
		}
	}

	/** Provider IDs, exact coordinates and provider fields are all forbidden from logs. */
	@Override
	public String toString() {
		return "PlaceObservation[providerCode=" + this.providerCode
				+ ", providerPlaceId=<redacted>, fields=<redacted>"
				+ ", providerRank=" + this.providerRank + "]";
	}
}
