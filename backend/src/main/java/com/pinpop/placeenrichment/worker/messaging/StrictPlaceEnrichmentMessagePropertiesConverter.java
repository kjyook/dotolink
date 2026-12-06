package com.pinpop.placeenrichment.worker.messaging;

import java.util.List;
import java.util.Map;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Envelope;

import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.support.DefaultMessagePropertiesConverter;

/**
 * Preserves whether the raw AMQP message used only the five approved properties.
 * Spring otherwise erases presence for values such as explicit priority {@code 0}.
 */
public final class StrictPlaceEnrichmentMessagePropertiesConverter
		extends DefaultMessagePropertiesConverter {

	static final String EXACT_PROPERTIES_HEADER =
			"pinpop_internal_place_enrichment_exact_properties";

	@Override
	public MessageProperties toMessageProperties(AMQP.BasicProperties source,
			Envelope envelope, String charset) {
		boolean exactHeaders = exactHeaders(source.getHeaders());
		boolean safeDeliveryMode = safeDeliveryMode(source.getDeliveryMode());
		AMQP.BasicProperties safeSource = exactHeaders && safeDeliveryMode
                && (source.getHeaders() == null || !source.getHeaders().containsKey("traceparent"))
				? source : safeForSpring(source, exactHeaders, safeDeliveryMode);
		MessageProperties mapped =
				super.toMessageProperties(safeSource, envelope, charset);
		mapped.setHeader(EXACT_PROPERTIES_HEADER,
				exactHeaders && exactAdditionalProperties(source));
		return mapped;
	}

	private static boolean exactAdditionalProperties(AMQP.BasicProperties source) {
		return source.getCorrelationId() == null
				&& source.getReplyTo() == null
				&& source.getExpiration() == null
				&& source.getPriority() == null
				&& source.getType() == null
				&& source.getUserId() == null
				&& source.getAppId() == null
				&& source.getClusterId() == null;
	}

	private static boolean exactHeaders(Map<String, Object> headers) {
		if (headers == null) {
			return true;
		}
		if (headers.isEmpty() || headers.keySet().stream()
				.anyMatch(name -> !PlaceEnrichmentRequestDecoder.brokerHeader(name))) {
			return false;
		}
		if (!headers.containsKey("x-death")) {
			return true;
		}
		Object death = headers.get("x-death");
		return death instanceof List<?> values && !values.isEmpty()
				&& values.stream().allMatch(Map.class::isInstance);
	}

	private static Map<String, Object> safeHeaders(Map<String, Object> headers, boolean keep) {
        if (!keep || headers == null) return null;
        if (!headers.containsKey("traceparent")) return headers;
        Map<String, Object> safe = new java.util.HashMap<>(headers);
        Object value = safe.remove("traceparent");
        String wire = value instanceof String text ? text
                : value instanceof com.rabbitmq.client.LongString text && text.length() == 55
                    ? new String(text.getBytes(), java.nio.charset.StandardCharsets.US_ASCII) : null;
        String carrier = com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext.normalize(wire);
        if (carrier != null) safe.put("traceparent", carrier);
        return safe.isEmpty() ? null : safe;
    }

    private static boolean safeDeliveryMode(Integer deliveryMode) {
		return deliveryMode == null || deliveryMode == 1 || deliveryMode == 2;
	}

	private static AMQP.BasicProperties safeForSpring(AMQP.BasicProperties source,
			boolean keepHeaders, boolean keepDeliveryMode) {
		return new AMQP.BasicProperties.Builder()
				.contentType(source.getContentType())
				.contentEncoding(source.getContentEncoding())
				.headers(safeHeaders(source.getHeaders(), keepHeaders))
				.deliveryMode(keepDeliveryMode ? source.getDeliveryMode() : null)
				.priority(source.getPriority())
				.correlationId(source.getCorrelationId())
				.replyTo(source.getReplyTo())
				.expiration(source.getExpiration())
				.messageId(source.getMessageId())
				.timestamp(source.getTimestamp())
				.type(source.getType())
				.userId(source.getUserId())
				.appId(source.getAppId())
				.clusterId(source.getClusterId())
				.build();
	}
}
