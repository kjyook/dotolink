package com.pinpop.modelinference.infrastructure.gemini;

import java.util.Arrays;

/** A Gemini response whose body was bounded before parsing, compared by value. */
public record GeminiBoundedResponse(int statusCode, byte[] body, Integer retryAfterSeconds) {

    public GeminiBoundedResponse(int statusCode, byte[] body) {
        this(statusCode, body, null);
    }

	public GeminiBoundedResponse {
		if (statusCode < 100 || statusCode > 599 || body == null) {
			throw new IllegalArgumentException("Gemini response status and body must be present");
		}
        if (retryAfterSeconds != null && (statusCode != 429 || retryAfterSeconds < 0 || retryAfterSeconds > 86_400)) {
            throw new IllegalArgumentException("invalid Gemini retry delay");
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
		return other instanceof GeminiBoundedResponse response
				&& this.statusCode == response.statusCode
                && java.util.Objects.equals(this.retryAfterSeconds, response.retryAfterSeconds)
				&& Arrays.equals(this.body, response.body);
	}

	@Override
	public int hashCode() {
		return java.util.Objects.hash(this.statusCode, Arrays.hashCode(this.body), this.retryAfterSeconds);
	}

	@Override
	public String toString() {
		return "GeminiBoundedResponse[statusCode=" + this.statusCode
				+ ", body=<redacted " + this.body.length + " bytes>]";
	}
}
