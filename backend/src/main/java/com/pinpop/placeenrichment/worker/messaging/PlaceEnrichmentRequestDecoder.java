package com.pinpop.placeenrichment.worker.messaging;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Strict order-independent consumer decoder for place-enrichment-request.v1. */
public final class PlaceEnrichmentRequestDecoder {

	private static final int MAX_BODY_BYTES = 1_024;

	private static final Set<String> FIELDS = Set.of(
			"schemaVersion", "jobId", "provider", "providerPlaceId", "requestedAt");

	private static final Set<String> BROKER_HEADERS = Set.of(
			"x-death", "x-delivery-count",
			"x-first-death-exchange", "x-first-death-queue", "x-first-death-reason",
			"x-last-death-exchange", "x-last-death-queue", "x-last-death-reason");

	private final ObjectMapper mapper = JsonMapper.builder(JsonFactory.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

	public DecodedRequest decode(Message message) {
		try {
			if (message == null || message.getBody() == null || message.getBody().length == 0
					|| message.getBody().length > MAX_BODY_BYTES) {
				throw poison();
			}
			DecodedRequest decoded = decodeBody(message.getBody());
			validateProperties(message.getMessageProperties(), decoded);
			return decoded;
		}
		catch (TransportPoison failure) {
			throw failure;
		}
		catch (RuntimeException failure) {
			throw poison();
		}
	}

	public DecodedRequest decodeBody(byte[] body) {
        if (body == null || body.length == 0 || body.length > MAX_BODY_BYTES) throw poison();
		try (var parser = this.mapper.createParser(strictUtf8(body))) {
			JsonNode root = this.mapper.readTree(parser);
            if(root==null||!root.isObject()||parser.nextToken()!=null)throw poison();
            boolean shared="shared-place-enrichment-job.v1".equals(text(root,"schemaVersion"));
            boolean neutral=shared||"place-enrichment-request.v2".equals(text(root,"schemaVersion"));
            if(neutral) {
                if(!fields(root).equals(Set.of("schemaVersion","jobId","profile","requestedAt"))
                        || !(shared?"shared-place-enrichment.v1":"naver-direct-enrichment.v1").equals(text(root,"profile")))throw poison();
            } else if(!fields(root).equals(FIELDS)||!"place-enrichment-request.v1".equals(text(root,"schemaVersion"))
                    ||!"KAKAO".equals(text(root,"provider")))throw poison();
			String jobIdText = text(root, "jobId");
			UUID jobId = UUID.fromString(jobIdText);
			if (!jobId.toString().equals(jobIdText)) {
				throw poison();
			}
			String providerPlaceId = neutral?null:text(root, "providerPlaceId");
			if (!neutral && !providerPlaceId.matches("[0-9]{1,32}")) {
				throw poison();
			}
			String requestedAtText = text(root, "requestedAt");
			Instant requestedAt = Instant.parse(requestedAtText);
			if (requestedAt.getNano() != 0 || !requestedAt.toString().equals(requestedAtText)) {
				throw poison();
			}
			return new DecodedRequest(jobId,providerPlaceId,requestedAt,shared?"shared-place-enrichment.v1":neutral?"naver-direct-enrichment.v1":"place-enrichment.v1");
		}
	}

	private static void validateProperties(MessageProperties properties,
			DecodedRequest decoded) {
		if (properties == null
				|| !"application/json".equals(properties.getContentType())
				|| !"UTF-8".equals(properties.getContentEncoding())
				// Spring stores inbound wire delivery mode separately from its outbound
				// default. Requiring the received value avoids accepting a missing mode.
				|| properties.getDeliveryMode() != null
				|| properties.getReceivedDeliveryMode() != MessageDeliveryMode.PERSISTENT
				|| !decoded.jobId().toString().equals(properties.getMessageId())
				|| properties.getTimestamp() == null
				|| !decoded.requestedAt().equals(properties.getTimestamp().toInstant())
				|| properties.getCorrelationId() != null
				|| properties.getReplyTo() != null
				|| properties.getExpiration() != null
				// Spring AMQP represents an absent wire priority as its local default 0.
				|| !Integer.valueOf(0).equals(properties.getPriority())
				|| properties.getType() != null
				|| properties.getUserId() != null
				|| properties.getReceivedUserId() != null
				|| properties.getAppId() != null
				|| properties.getClusterId() != null
				|| !Boolean.TRUE.equals(properties.getHeader(
						StrictPlaceEnrichmentMessagePropertiesConverter.EXACT_PROPERTIES_HEADER))
				|| properties.getHeaders().keySet().stream().anyMatch(name ->
						!brokerHeader(name)
								&& !StrictPlaceEnrichmentMessagePropertiesConverter
										.EXACT_PROPERTIES_HEADER.equals(name))) {
			throw poison();
		}
	}

	static boolean brokerHeader(String name) {
		return "traceparent".equals(name) || BROKER_HEADERS.contains(name);
	}

	private static String strictUtf8(byte[] body) {
		if (body.length >= 3 && (body[0] & 0xff) == 0xef
				&& (body[1] & 0xff) == 0xbb && (body[2] & 0xff) == 0xbf) {
			throw poison();
		}
		try {
			return StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(body)).toString();
		}
		catch (CharacterCodingException failure) {
			throw poison();
		}
	}

	private static String text(JsonNode root, String name) {
		JsonNode value = root.get(name);
		if (value == null || !value.isString()) {
			throw poison();
		}
		return value.asString();
	}

	private static Set<String> fields(JsonNode root) {
		Set<String> fields = new HashSet<>();
		fields.addAll(root.propertyNames());
		return Set.copyOf(fields);
	}

	private static TransportPoison poison() {
		return new TransportPoison();
	}

	public record DecodedRequest(UUID jobId, String providerPlaceId, Instant requestedAt,String profile) {
        public DecodedRequest(UUID jobId,String providerPlaceId,Instant requestedAt){this(jobId,providerPlaceId,requestedAt,"place-enrichment.v1");}
	}

	public static final class TransportPoison extends IllegalArgumentException {

		private TransportPoison() {
			super("invalid place enrichment transport");
		}
	}
}
