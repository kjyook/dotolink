package com.pinpop.extraction.api;

import java.io.IOException;
import java.time.Duration;

import com.pinpop.extraction.application.port.in.InstagramUrlValidation;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Decodes and validates the exact HTTP request contract before the application use case runs. */
public final class ExtractionPreviewRequestDecoder {

	private static final ObjectMapper REQUEST_MAPPER = PreviewJson.canonicalMapper();

	private final BoundedRequestBodyReader bodyReader;

	public ExtractionPreviewRequestDecoder(BoundedRequestBodyReader bodyReader) {
		this.bodyReader = bodyReader;
	}

	Result decode(HttpServletRequest request, Duration remainingBudget) {
		if (!isApplicationJson(request.getContentType())) {
			return new Rejected(ProblemCode.UNSUPPORTED_REQUEST_MEDIA_TYPE, false);
		}
		if (request.getContentLengthLong() > PreviewHttpContract.REQUEST_BODY_CURRENT_CAP_BYTES) {
			return new Rejected(ProblemCode.REQUEST_TOO_LARGE, false);
		}

		BoundedRequestBodyReader.Result body;
		try {
			body = this.bodyReader.read(
					request.getInputStream(),
					request.getContentLengthLong(),
					PreviewHttpContract.REQUEST_BODY_CURRENT_CAP_BYTES,
					remainingBudget);
		}
		catch (IOException exception) {
			return new Rejected(ProblemCode.INVALID_REQUEST, false);
		}
		if (body instanceof BoundedRequestBodyReader.TooLarge) {
			return new Rejected(ProblemCode.REQUEST_TOO_LARGE, false);
		}
		if (body instanceof BoundedRequestBodyReader.TimedOut) {
			return new Rejected(ProblemCode.INTERNAL_ERROR, true);
		}
		if (!(body instanceof BoundedRequestBodyReader.Accepted accepted)) {
			return new Rejected(ProblemCode.INVALID_REQUEST, false);
		}

		ExtractionPreviewRequest previewRequest;
		try {
			previewRequest = parseRequest(accepted.bytes());
		}
		catch (RuntimeException exception) {
			return new Rejected(ProblemCode.INVALID_REQUEST, false);
		}
		InstagramUrlValidation.Result validation =
				InstagramUrlValidation.validate(previewRequest.url());
		if (validation instanceof InstagramUrlValidation.Invalid invalid) {
			return new Rejected(ProblemCode.valueOf(invalid.failure().name()), false);
		}
		return new Accepted(((InstagramUrlValidation.Valid) validation).url());
	}

	private static ExtractionPreviewRequest parseRequest(byte[] bytes) {
		JsonNode root = parseSingleRequest(bytes);
		if (root == null || !root.isObject()) {
			throw new IllegalArgumentException("request must be an exact JSON object");
		}
		if (root.size() == 0) {
			return new ExtractionPreviewRequest(null);
		}
		if (root.size() != 1 || !root.has("url")) {
			throw new IllegalArgumentException("request may only contain url");
		}
		JsonNode url = root.get("url");
		if (!url.isString()) {
			throw new IllegalArgumentException("request url must be a string");
		}
		return new ExtractionPreviewRequest(url.stringValue());
	}

	private static JsonNode parseSingleRequest(byte[] bytes) {
		try (JsonParser parser = REQUEST_MAPPER.tokenStreamFactory().createParser(bytes)) {
			if (parser.nextToken() == null) {
				throw new IllegalArgumentException("request must not be empty");
			}
			JsonNode root = REQUEST_MAPPER.readTree(parser);
			if (parser.nextToken() != null) {
				throw new IllegalArgumentException("request must contain one JSON document");
			}
			return root;
		}
		catch (JacksonException exception) {
			throw new IllegalArgumentException("request must be valid JSON", exception);
		}
	}

	private static boolean isApplicationJson(String contentType) {
		if (contentType == null) {
			return false;
		}
		try {
			MediaType parsed = MediaType.parseMediaType(contentType);
			return "application".equalsIgnoreCase(parsed.getType())
					&& "json".equalsIgnoreCase(parsed.getSubtype());
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	sealed interface Result permits Accepted, Rejected {
	}

	record Accepted(NormalizedInstagramUrl target) implements Result {
	}

	record Rejected(ProblemCode problemCode, boolean cancelRequest) implements Result {
	}
}
