package com.pinpop.placeenrichment.infrastructure.observability;

import java.nio.charset.StandardCharsets;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;

/** Fixed-order closed JSON; never delegates an arbitrary object to a serializer. */
public final class MapFirstDiagnosticEncoder {
	private MapFirstDiagnosticEncoder() { }
	public static String encode(MapFirstDiagnosticEvent event) {
		StringBuilder json = new StringBuilder(768);
		json.append("{\"schema\":\"").append(MapFirstDiagnosticEvent.SCHEMA)
				.append("\",\"policy\":\"").append(MapFirstDiagnosticEvent.POLICY)
				.append("\",\"job_trace\":\"").append(event.jobTrace())
				.append("\",\"invocation_trace\":\"").append(event.invocationTrace())
				.append("\",\"kind\":\"").append(event.kind().name())
				.append("\",\"seq\":").append(event.sequence())
				.append(",\"first_seq\":").append(event.firstSequence())
				.append(",\"last_seq\":").append(event.lastSequence())
				.append(",\"count\":").append(event.count())
				.append(",\"time_ms\":").append(event.eventTimeMillis())
				.append(",\"duration_ms\":").append(event.durationMillis())
				.append(",\"attempt\":").append(number(event.attempt()))
				.append(",\"call_ordinal\":").append(number(event.callOrdinal()))
				.append(",\"stage\":\"").append(event.stage().name())
				.append("\",\"branch\":\"").append(event.branch().name())
				.append("\",\"outcome\":\"").append(event.outcome().name())
				.append("\",\"reason\":\"").append(event.reason().name())
				.append("\",\"field\":\"").append(event.field().name())
				.append("\",\"source_kind\":\"").append(event.sourceKind().name())
				.append("\",\"block\":\"").append(event.block().name())
				.append("\",\"coverage\":\"").append(event.coverage().name())
				.append("\",\"source_ordinal\":").append(number(event.sourceOrdinal()))
				.append(",\"fact_ordinal\":").append(number(event.factOrdinal()))
				.append(",\"inputs\":").append(event.inputCount())
				.append(",\"outputs\":").append(event.outputCount())
				.append(",\"bytes\":").append(event.byteCount())
				.append(",\"present\":").append(event.present())
				.append(",\"expected\":").append(event.expected())
				.append(",\"emitted\":").append(event.emitted())
				.append(",\"dropped\":").append(event.dropped()).append('}');
		String encoded = json.toString();
		if (encoded.getBytes(StandardCharsets.UTF_8).length > MapFirstDiagnosticEvent.EVENT_BYTE_CAP)
			throw new IllegalArgumentException("diagnostic encoding exceeds byte cap");
		return encoded;
	}
	private static String number(int value) { return value == -1 ? "\"UNKNOWN\"" : Integer.toString(value); }
}
