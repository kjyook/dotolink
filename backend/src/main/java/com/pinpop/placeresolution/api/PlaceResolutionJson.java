package com.pinpop.placeresolution.api;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Strict request parser and bounded canonical serializer for the v2 HTTP contract. */
final class PlaceResolutionJson {

	private static final ObjectMapper MAPPER = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
		.build();

	private PlaceResolutionJson() {
	}

	static ObjectMapper mapper() {
		return MAPPER;
	}

	static Serialization serialize(PlaceCandidateResolutionResponse response) {
		return serializeBounded(response);
	}

	static Serialization serialize(PlaceCandidateResolutionResponseV3 response) {
		return serializeBounded(response);
	}

	static Serialization serializeBounded(Object response, int cap) {
		return serializeBoundedAtCap(response, cap);
	}

	private static Serialization serializeBounded(Object response) {
		return serializeBoundedAtCap(response, PlaceResolutionHttpContract.RESPONSE_BODY_CURRENT_CAP_BYTES);
	}

	private static Serialization serializeBoundedAtCap(Object response, int cap) {
		BoundedOutputStream output = new BoundedOutputStream(cap);
		try {
			MAPPER.writeValue(output, response);
			return new Serialized(output.toByteArray());
		}
		catch (RuntimeException exception) {
			if (causedByLimit(exception)) {
				return new TooLarge();
			}
			throw exception;
		}
	}

	static byte[] serialize(PlaceResolutionProblemResponse problem) {
		return MAPPER.writeValueAsBytes(problem);
	}

	private static boolean causedByLimit(Throwable failure) {
		for (Throwable current = failure; current != null; current = current.getCause()) {
			if (current instanceof LimitExceeded) {
				return true;
			}
		}
		return false;
	}

	sealed interface Serialization permits Serialized, TooLarge {
	}

	record Serialized(byte[] bytes) implements Serialization {

		Serialized {
			bytes = bytes.clone();
		}

		@Override
		public byte[] bytes() {
			return this.bytes.clone();
		}
	}

	record TooLarge() implements Serialization {
	}

	/** Never allocates or accepts more than the approved public-response cap. */
	private static final class BoundedOutputStream extends OutputStream {

		private final int limit;

		private final ByteArrayOutputStream delegate;

		private BoundedOutputStream(int limit) {
			this.limit = limit;
			this.delegate = new ByteArrayOutputStream(Math.min(limit, 16 * 1_024));
		}

		@Override
		public void write(int value) {
			ensureCapacity(1);
			this.delegate.write(value);
		}

		@Override
		public void write(byte[] bytes, int offset, int length) {
			ensureCapacity(length);
			this.delegate.write(bytes, offset, length);
		}

		private void ensureCapacity(int additionalBytes) {
			if (additionalBytes < 0 || additionalBytes > this.limit - this.delegate.size()) {
				throw new LimitExceeded();
			}
		}

		private byte[] toByteArray() {
			return this.delegate.toByteArray();
		}
	}

	private static final class LimitExceeded extends RuntimeException {

		private static final long serialVersionUID = 1L;
	}
}
