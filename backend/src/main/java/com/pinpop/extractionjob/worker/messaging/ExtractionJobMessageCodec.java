package com.pinpop.extractionjob.worker.messaging;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.amqp.core.Message;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Strict, bounded, identifier-only extraction message contract. */
public final class ExtractionJobMessageCodec {

	public static final String SCHEMA_VERSION = "extraction-job-message.v1";
	public static final int MAX_BYTES = 1_024;
	private static final Set<String> FIELDS = Set.of("schemaVersion", "jobId");
	private final ObjectMapper mapper = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
			.build();

	public byte[] encode(UUID jobId) {
		String wire = "{\"schemaVersion\":\"" + SCHEMA_VERSION + "\",\"jobId\":\""
				+ jobId + "\"}";
		return wire.getBytes(StandardCharsets.US_ASCII);
	}

	public UUID decode(Message message) {
        if (message == null) throw new Poison();
        return decode(message.getBody());
    }

    public UUID decode(byte[] body) {
        if (body == null || body.length == 0 || body.length > MAX_BYTES) throw new Poison();
		try {
			JsonNode root = this.mapper.readTree(body);
			if (root == null || !root.isObject() || root.size() != 2) throw new Poison();
			for (String name : root.propertyNames()) if (!FIELDS.contains(name)) throw new Poison();
			if (!SCHEMA_VERSION.equals(root.path("schemaVersion").asText(null))) throw new Poison();
			String wire = root.path("jobId").asText(null);
			UUID id = UUID.fromString(wire);
			if (id.version() != 4 || id.variant() != 2
					|| !id.toString().equals(wire.toLowerCase(Locale.ROOT))) throw new Poison();
			return id;
		}
		catch (Poison failure) { throw failure; }
		catch (Exception failure) { throw new Poison(); }
	}

	public static final class Poison extends RuntimeException {
		private static final long serialVersionUID = 1L;
		public Poison() { super(null, null, false, false); }
	}
}
