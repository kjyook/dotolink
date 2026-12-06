package com.pinpop.placeresolution.infrastructure.kakao;

import java.util.Arrays;

/** A response body bounded during streaming and redacted in diagnostics. */
public record KakaoBoundedResponse(int statusCode, byte[] body) {

	public KakaoBoundedResponse {
		if (statusCode < 100 || statusCode > 599 || body == null) {
			throw new IllegalArgumentException("Kakao response status and body must be present");
		}
		body = body.clone();
	}

	@Override
	public byte[] body() {
		return this.body.clone();
	}

	public boolean isSuccess() {
		return this.statusCode >= 200 && this.statusCode < 300;
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof KakaoBoundedResponse response
				&& this.statusCode == response.statusCode
				&& Arrays.equals(this.body, response.body);
	}

	@Override
	public int hashCode() {
		return 31 * Integer.hashCode(this.statusCode) + Arrays.hashCode(this.body);
	}

	@Override
	public String toString() {
		return "KakaoBoundedResponse[statusCode=" + this.statusCode
				+ ", body=<redacted " + this.body.length + " bytes>]";
	}
}
