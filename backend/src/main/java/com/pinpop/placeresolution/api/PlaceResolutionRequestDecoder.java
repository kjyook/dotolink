package com.pinpop.placeresolution.api;

import java.io.IOException;
import java.time.Duration;

import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.ValidatePlaceResolutionUrlUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;

/** Decodes the exact {@code {"url": string}} request without importing another feature. */
public final class PlaceResolutionRequestDecoder {

	private final PlaceResolutionRequestBodyReader bodyReader;
	private final ValidatePlaceResolutionUrlUseCase urlValidation;

	public PlaceResolutionRequestDecoder(
			PlaceResolutionRequestBodyReader bodyReader,
			ValidatePlaceResolutionUrlUseCase urlValidation) {
		this.bodyReader = bodyReader;
		this.urlValidation = urlValidation;
	}

	Result decode(HttpServletRequest request) {
		return decode(request, PlaceResolutionContract.OVERALL_DEADLINE);
	}

	Result decode(HttpServletRequest request, Duration remainingRequestBudget) {
		if (!isApplicationJson(request.getContentType())) {
			return new Rejected(PlaceResolutionProblemCode.UNSUPPORTED_REQUEST_MEDIA_TYPE);
		}
		if (request.getContentLengthLong()
				> PlaceResolutionHttpContract.REQUEST_BODY_CURRENT_CAP_BYTES) {
			return new Rejected(PlaceResolutionProblemCode.REQUEST_TOO_LARGE);
		}

		PlaceResolutionRequestBodyReader.Result body;
		try {
			body = this.bodyReader.read(
					request.getInputStream(),
					request.getContentLengthLong(),
					PlaceResolutionHttpContract.REQUEST_BODY_CURRENT_CAP_BYTES,
					remainingRequestBudget);
		}
		catch (IOException exception) {
			return new Rejected(PlaceResolutionProblemCode.INVALID_REQUEST);
		}
		if (body instanceof PlaceResolutionRequestBodyReader.TooLarge) {
			return new Rejected(PlaceResolutionProblemCode.REQUEST_TOO_LARGE);
		}
		if (body instanceof PlaceResolutionRequestBodyReader.TimedOut) {
			return new TimedOut();
		}
		if (!(body instanceof PlaceResolutionRequestBodyReader.Accepted accepted)) {
			return new Rejected(PlaceResolutionProblemCode.INVALID_REQUEST);
		}

		try {
			String rawUrl = parseRequest(accepted.bytes());
			ValidatePlaceResolutionUrlUseCase.Result validation = this.urlValidation.validate(rawUrl);
			if (validation instanceof ValidatePlaceResolutionUrlUseCase.Rejected rejected) {
				return new Rejected(PlaceResolutionProblemCode.valueOf(rejected.failure().name()));
			}
			return new Accepted(
					((ValidatePlaceResolutionUrlUseCase.Accepted) validation).normalizedUrl());
		}
		catch (RuntimeException exception) {
			return new Rejected(PlaceResolutionProblemCode.INVALID_REQUEST);
		}
	}

	private static String parseRequest(byte[] bytes) {
		JsonNode root = parseSingleDocument(bytes);
		if (root == null || !root.isObject()) {
			throw new IllegalArgumentException("request must be an exact JSON object");
		}
		if (root.size() == 0) {
			return null;
		}
		if (root.size() != 1 || !root.has("url") || !root.get("url").isString()) {
			throw new IllegalArgumentException("request may only contain one string url");
		}
		return root.get("url").stringValue();
	}

	private static JsonNode parseSingleDocument(byte[] bytes) {
		try (JsonParser parser = PlaceResolutionJson.mapper()
				.tokenStreamFactory().createParser(bytes)) {
			if (parser.nextToken() == null) {
				throw new IllegalArgumentException("request must not be empty");
			}
			JsonNode root = PlaceResolutionJson.mapper().readTree(parser);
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

	sealed interface Result permits Accepted, Rejected, TimedOut {
	}

	record Accepted(String rawUrl) implements Result {
	}

	record Rejected(PlaceResolutionProblemCode problemCode) implements Result {
	}

	record TimedOut() implements Result {
	}
}
