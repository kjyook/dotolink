package com.pinpop.placeenrichment.worker.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.worker.messaging.ManualPlaceEnrichmentDelivery.Outcome;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder.DecodedRequest;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder.TransportPoison;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;

class PlaceEnrichmentRequestDecoderTest {

	private static final UUID JOB_ID =
			UUID.fromString("17800000-0000-0000-0000-000000000178");

	private static final Instant REQUESTED_AT = Instant.parse("2026-09-02T01:23:45Z");

	private static final String CANONICAL =
			"{\"schemaVersion\":\"place-enrichment-request.v1\","
					+ "\"jobId\":\"" + JOB_ID + "\",\"provider\":\"KAKAO\","
					+ "\"providerPlaceId\":\"123456789\","
					+ "\"requestedAt\":\"2026-09-02T01:23:45Z\"}";

	private final PlaceEnrichmentRequestDecoder decoder =
			new PlaceEnrichmentRequestDecoder();

	@Test
	void decoderAcceptsCanonicalAndOrderIndependentBodies() {
		DecodedRequest expected = new DecodedRequest(JOB_ID, "123456789", REQUESTED_AT);
		assertThat(this.decoder.decode(message(CANONICAL, properties()))).isEqualTo(expected);

		String reordered = "{\"requestedAt\":\"2026-09-02T01:23:45Z\","
				+ "\"providerPlaceId\":\"123456789\",\"provider\":\"KAKAO\","
				+ "\"jobId\":\"" + JOB_ID + "\","
				+ "\"schemaVersion\":\"place-enrichment-request.v1\"}";
		assertThat(this.decoder.decode(message(reordered, properties()))).isEqualTo(expected);
	}

	@Test
	void decoderRejectsEveryClosedRootAndCanonicalValueViolation() {
		for (String hostile : List.of(
				CANONICAL.replaceFirst("}$", ",\"unknown\":true}"),
				CANONICAL.replace("\"provider\":\"KAKAO\",", ""),
				CANONICAL.replace("\"provider\":\"KAKAO\"",
						"\"provider\":\"KAKAO\",\"provider\":\"KAKAO\""),
				CANONICAL.replace("\"provider\":\"KAKAO\"", "\"provider\":1"),
				CANONICAL.replace("place-enrichment-request.v1", "other"),
				CANONICAL.replace("\"KAKAO\"", "\"kakao\""),
				CANONICAL.replace(JOB_ID.toString(),
						"17800000-0000-0000-0000-00000000017A"),
				CANONICAL.replace("123456789", ""),
				CANONICAL.replace("123456789", "1".repeat(33)),
				CANONICAL.replace("123456789", "１"),
				CANONICAL.replace("2026-09-02T01:23:45Z",
						"2026-09-02T01:23:45.000Z"),
				CANONICAL.replace("2026-09-02T01:23:45Z",
						"2026-09-02T10:23:45+09:00"))) {
			assertThatThrownBy(() -> this.decoder.decode(message(hostile, properties())))
					.as(hostile)
					.isInstanceOf(TransportPoison.class)
					.hasMessage("invalid place enrichment transport");
		}
	}

	@Test
	void decoderRejectsMissingWrongOrAdditionalApplicationProperties() {
		List<Consumer<MessageProperties>> hostile = List.of(
				properties -> properties.setContentType("text/plain"),
				properties -> properties.setContentEncoding("utf-8"),
				properties -> properties.setReceivedDeliveryMode(
						MessageDeliveryMode.NON_PERSISTENT),
				properties -> properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT),
				properties -> properties.setMessageId(UUID.randomUUID().toString()),
				properties -> properties.setTimestamp(Date.from(REQUESTED_AT.plusSeconds(1))),
				properties -> properties.setCorrelationId("private"),
				properties -> properties.setReplyTo("unexpected"),
				properties -> properties.setExpiration("60000"),
				properties -> properties.setPriority(1),
				properties -> properties.setType("unexpected"),
				properties -> properties.setReceivedUserId("unexpected"),
				properties -> properties.setAppId("unexpected"),
				properties -> properties.setClusterId("unexpected"),
				properties -> properties.setHeader("retryCount", 1));
		for (Consumer<MessageProperties> mutation : hostile) {
			MessageProperties properties = properties();
			mutation.accept(properties);
			assertThatThrownBy(() -> this.decoder.decode(message(CANONICAL, properties)))
					.isInstanceOf(TransportPoison.class)
					.hasMessage("invalid place enrichment transport");
		}
	}

	@Test
	void decoderAllowsOnlyBrokerDeliveryAndDeathMetadata() {
		Map<String, Object> headers = new LinkedHashMap<>();
		headers.put("x-delivery-count", 2L);
		headers.put("x-death", List.of(Map.of("count", 2L)));
		headers.put("x-first-death-queue", "broker-owned");
		headers.put("x-first-death-exchange", "broker-owned");
		headers.put("x-first-death-reason", "rejected");
		headers.put("x-last-death-queue", "broker-owned");
		headers.put("x-last-death-exchange", "broker-owned");
		headers.put("x-last-death-reason", "expired");
		MessageProperties broker = properties(builder -> builder.headers(headers));

		assertThat(this.decoder.decode(message(CANONICAL, broker)))
				.isEqualTo(new DecodedRequest(JOB_ID, "123456789", REQUESTED_AT));
	}

	@Test
	void rawConverterRejectsPropertiesWhosePresenceSpringWouldOtherwiseErase() {
		for (Consumer<AMQP.BasicProperties.Builder> mutation :
				List.<Consumer<AMQP.BasicProperties.Builder>>of(
				builder -> builder.deliveryMode(3),
				builder -> builder.priority(0),
				builder -> builder.correlationId(""),
				builder -> builder.headers(Map.of()),
				builder -> builder.headers(Map.of("retryCount", 0)),
				builder -> builder.headers(Map.of("x-death", "malformed")),
				builder -> builder.headers(Map.of("x-death", List.of())),
				builder -> builder.headers(Map.of(
						"x-death", List.of(Map.of("count", 1L), "malformed"))))) {
			MessageProperties hostile = properties(mutation);
			assertThatThrownBy(() -> this.decoder.decode(message(CANONICAL, hostile)))
					.isInstanceOf(TransportPoison.class)
					.hasMessage("invalid place enrichment transport")
					.hasNoCause();
		}
	}

	@Test
	void decoderRejectsEmptyOversizeTrailingMalformedAndNonUtf8BodiesWithoutEchoing() {
		byte[] utf8Bom = new byte[CANONICAL.getBytes(StandardCharsets.UTF_8).length + 3];
		utf8Bom[0] = (byte) 0xef;
		utf8Bom[1] = (byte) 0xbb;
		utf8Bom[2] = (byte) 0xbf;
		System.arraycopy(CANONICAL.getBytes(StandardCharsets.UTF_8), 0, utf8Bom, 3,
				CANONICAL.getBytes(StandardCharsets.UTF_8).length);
		for (byte[] hostile : List.of(new byte[0], new byte[1_025],
				(CANONICAL + "{}").getBytes(StandardCharsets.UTF_8),
				"not-json-private-value".getBytes(StandardCharsets.UTF_8),
				CANONICAL.getBytes(StandardCharsets.UTF_16LE),
				utf8Bom,
				new byte[] {(byte) 0xc3, 0x28})) {
			assertThatThrownBy(() -> this.decoder.decode(new Message(hostile, properties())))
					.isInstanceOf(TransportPoison.class)
					.hasMessage("invalid place enrichment transport")
					.hasNoCause()
					.message().doesNotContain("private-value");
		}
	}

	@Test
	void manualDeliveryHasExactlyThreeExplicitBrokerActions() throws Exception {
		Channel channel = mock(Channel.class);
		ManualPlaceEnrichmentDelivery delivery = new ManualPlaceEnrichmentDelivery();

		delivery.complete(channel, 1L, Outcome.ACK);
		delivery.complete(channel, 2L, Outcome.NACK_REQUEUE);
		delivery.complete(channel, 3L, Outcome.REJECT_NO_REQUEUE);

		verify(channel).basicAck(1L, false);
		verify(channel).basicNack(2L, false, true);
		verify(channel).basicReject(3L, false);
		verifyNoMoreInteractions(channel);
		assertThat(Outcome.values())
				.containsExactly(Outcome.ACK, Outcome.NACK_REQUEUE,
						Outcome.REJECT_NO_REQUEUE);
		assertThatThrownBy(() -> delivery.complete(channel, 0L, Outcome.ACK))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static Message message(String body, MessageProperties properties) {
		return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
	}

	private static MessageProperties properties() {
		return properties(builder -> {
		});
	}

	private static MessageProperties properties(
			Consumer<AMQP.BasicProperties.Builder> mutation) {
		AMQP.BasicProperties.Builder builder = new AMQP.BasicProperties.Builder()
				.contentType("application/json")
				.contentEncoding("UTF-8")
				.deliveryMode(2)
				.messageId(JOB_ID.toString())
				.timestamp(Date.from(REQUESTED_AT));
		mutation.accept(builder);
		return new StrictPlaceEnrichmentMessagePropertiesConverter().toMessageProperties(
				builder.build(),
				new Envelope(1L, false, RabbitPlaceEnrichmentTopology.EXCHANGE,
						RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE),
				"UTF-8");
	}

    @Test void optionalCanonicalContextAndMalformedValuesKeepTheExistingEnvelopeContract() {
        String carrier="00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        for (Object value : List.of(carrier, com.rabbitmq.client.impl.LongStringHelper.asLongString(carrier),
                "private malformed value", 7, Map.of("private", "sentinel"))) {
            var properties=properties(builder->builder.headers(Map.of("traceparent",value)));
            assertThat(decoder.decode(message(CANONICAL,properties))).isEqualTo(new DecodedRequest(JOB_ID,"123456789",REQUESTED_AT));
            assertThat((String)properties.getHeader("traceparent")).isEqualTo(
                    value.equals(carrier)||value instanceof com.rabbitmq.client.LongString ? carrier : null);
        }
        assertThatThrownBy(()->decoder.decode(message(CANONICAL,properties(builder->builder.headers(Map.of("traceparent",carrier,"baggage","private")))))).isInstanceOf(TransportPoison.class);
    }
}
