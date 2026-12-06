package com.pinpop.placeresolution.application.service;

import java.nio.charset.StandardCharsets;

import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1.Resolution;

/** Internal v1 query composition; response shape does not depend on this policy. */
final class KakaoQueryPolicyV1 {

	static final String POLICY_VERSION = "kakao-query-v1";

	private KakaoQueryPolicyV1() {
	}

	static Query compose(
			Resolution region,
			ContextField placeName,
			ContextField branchHint) {
		if (region == null || placeName == null || branchHint == null || !placeName.isPresent()) {
			throw new IllegalArgumentException("query inputs must be present and placeName must be valid");
		}
		StringBuilder query = new StringBuilder();
		if (region.effectiveRegion() != null) {
			query.append(region.effectiveRegion().displayText()).append(' ');
		}
		query.append(placeName.value());
		if (branchHint.isPresent()) {
			query.append(' ').append(branchHint.value());
		}
		String value = query.toString();
		return new Query(value, value.getBytes(StandardCharsets.UTF_8).length);
	}

	record Query(String value, int utf8Bytes) {

		public Query {
			if (value == null || value.isBlank()) {
				throw new IllegalArgumentException("query must be nonblank");
			}
			if (utf8Bytes != value.getBytes(StandardCharsets.UTF_8).length) {
				throw new IllegalArgumentException("utf8Bytes must equal the encoded query length");
			}
		}

		public boolean eligible() {
			return this.utf8Bytes <= PlaceResolutionContract.MAX_QUERY_BYTES;
		}

		@Override
		public String toString() {
			return "Query[value=<redacted>, utf8Bytes=" + this.utf8Bytes + "]";
		}
	}
}
