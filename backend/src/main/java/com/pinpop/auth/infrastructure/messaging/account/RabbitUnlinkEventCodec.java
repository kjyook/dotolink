package com.pinpop.auth.infrastructure.messaging.account;

import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Strict canonical codec; raw Kakao subjects and provider payloads have no field. */
public final class RabbitUnlinkEventCodec {

	private static final Set<String> FIELDS = Set.of(
			"schemaVersion", "eventId", "deliveryAttempt", "provider",
			"subjectLookupKeyId", "subjectLookupHmac", "receivedAt", "referrer");

	private final ObjectMapper mapper = JsonMapper.builder(JsonFactory.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

	public byte[] encode(UnlinkEvent event) {
		ObjectNode root = this.mapper.createObjectNode();
		root.put("schemaVersion", "1");
		root.put("eventId", event.eventId().toString());
		root.put("deliveryAttempt", event.deliveryAttempt());
		root.put("provider", "kakao");
		root.put("subjectLookupKeyId", event.subjectLookup().keyId());
		root.put("subjectLookupHmac", Base64.getUrlEncoder().withoutPadding()
				.encodeToString(event.subjectLookup().hmac()));
		root.put("receivedAt", event.receivedAt().toString());
		root.put("referrer", event.referrer().name());
		return this.mapper.writeValueAsBytes(root);
	}

	public UnlinkEvent decode(byte[] body) {
		if (body == null || body.length == 0 || body.length > 4_096) {
			throw new IllegalArgumentException("invalid unlink event body");
		}
		try (var parser = this.mapper.createParser(body)) {
			JsonNode root = this.mapper.readTree(parser);
			if (root == null || !root.isObject() || parser.nextToken() != null
					|| !fields(root).equals(FIELDS)
					|| !text(root, "schemaVersion").equals("1")
					|| !text(root, "provider").equals("kakao")) {
				throw new IllegalArgumentException("invalid unlink event envelope");
			}
			JsonNode attempt = root.get("deliveryAttempt");
			if (!attempt.isIntegralNumber() || !attempt.canConvertToInt()) {
				throw new IllegalArgumentException("invalid unlink delivery attempt");
			}
			String encodedHmac = text(root, "subjectLookupHmac");
			byte[] hmac = Base64.getUrlDecoder().decode(encodedHmac);
			if (hmac.length != 32 || !Base64.getUrlEncoder().withoutPadding()
					.encodeToString(hmac).equals(encodedHmac)) {
				throw new IllegalArgumentException("invalid unlink subject lookup");
			}
			String receivedAt = text(root, "receivedAt");
			Instant instant = Instant.parse(receivedAt);
			if (!instant.toString().equals(receivedAt) || instant.getNano() % 1_000 != 0) {
				throw new IllegalArgumentException("noncanonical unlink receivedAt");
			}
			String eventId = text(root, "eventId");
			UUID parsedEventId = UUID.fromString(eventId);
			if (!parsedEventId.toString().equals(eventId)) {
				throw new IllegalArgumentException("noncanonical unlink eventId");
			}
			return new UnlinkEvent(
					parsedEventId,
					attempt.asInt(),
					new SubjectLookup(text(root, "subjectLookupKeyId"), hmac),
					instant,
					UnlinkReferrer.valueOf(text(root, "referrer")));
		}
		catch (RuntimeException failure) {
			throw new IllegalArgumentException("invalid unlink event envelope", failure);
		}
	}

	private static String text(JsonNode root, String name) {
		JsonNode value = root.get(name);
		if (value == null || !value.isTextual()) {
			throw new IllegalArgumentException("invalid unlink event field");
		}
		return value.asText();
	}

	private static Set<String> fields(JsonNode root) {
		Set<String> names = new HashSet<>();
		names.addAll(root.propertyNames());
		return Set.copyOf(names);
	}
}
