package com.pinpop.placeresolution.concurrencystudy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Canonical PP-154 seed-0 external timing projection shared by both subjects. */
final class ProductionTimingProjection {

	static final String VERSION =
			"pinpop.place-resolution-provider-concurrency-timing-projection/v2";
	static final int LOGICAL_SECOND_TO_WALL_MILLIS = 1;
	private static final long LOGICAL_TO_WALL_NANOS_DIVISOR = 1_000L;
	private static final long TRIGGER_OFFSET_NANOS = 100_000_000L;
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final Projection CANONICAL = build();

	private ProductionTimingProjection() {
	}

	static String digest() {
		return CANONICAL.digest();
	}

	static byte[] bytes() {
		return CANONICAL.bytes().clone();
	}

	static List<Request> requests(String workloadId) {
		List<Request> requests = CANONICAL.requests().get(workloadId);
		if (requests == null) {
			throw new IllegalArgumentException("unknown timing workload");
		}
		return requests;
	}

	static long wallNanosFromLogicalNanos(long logicalNanos) {
		if (logicalNanos < 0) {
			throw new IllegalArgumentException("logical timing must be nonnegative");
		}
		return Math.floorDiv(logicalNanos, LOGICAL_TO_WALL_NANOS_DIVISOR);
	}

	static long wallNanosFromLogicalMillis(long logicalMillis) {
		if (logicalMillis < 0) {
			throw new IllegalArgumentException("logical timing must be nonnegative");
		}
		return Math.multiplyExact(logicalMillis, 1_000L);
	}

	private static Projection build() {
		ObjectNode root = MAPPER.createObjectNode();
		root.put("schemaVersion", VERSION);
		root.put("logicalSecondToWallMillis", LOGICAL_SECOND_TO_WALL_MILLIS);
		ArrayNode workloads = root.putArray("workloads");
		Map<String, List<Request>> byWorkload = new LinkedHashMap<>();
		for (String workloadId : ProviderScopedConcurrencyBenchmark.WORKLOADS) {
			ObjectNode workload = workloads.addObject();
			workload.put("workloadId", workloadId);
			ArrayNode requests = workload.putArray("requests");
			List<Request> projected = StudyProtocol.trace(workloadId, 0).stream()
					.sorted(Comparator.comparingInt(StudyProtocol.RequestTrace::traceOrdinal))
					.map(ProductionTimingProjection::project)
					.toList();
			for (Request request : projected) {
				ObjectNode node = requests.addObject();
				node.put("requestOrdinal", request.requestOrdinal());
				node.put("route", request.route());
				node.put("offerAtNanos", request.offerAtNanos());
				node.put("triggerKind", request.triggerKind());
				if (request.triggerAtNanos() == null) {
					node.putNull("triggerAtNanos");
				}
				else {
					node.put("triggerAtNanos", request.triggerAtNanos());
				}
				node.put("expectedTerminalClass", request.expectedTerminalClass());
			}
			byWorkload.put(workloadId, List.copyOf(projected));
		}
		byte[] json = MAPPER.writeValueAsBytes(root);
		byte[] canonical = java.util.Arrays.copyOf(json, json.length + 1);
		canonical[canonical.length - 1] = '\n';
		return new Projection(
				canonical, sha256(canonical), Map.copyOf(byWorkload));
	}

	private static Request project(StudyProtocol.RequestTrace trace) {
		long offerAtNanos = Math.multiplyExact(trace.offerAtMillis(), 1_000_000L);
		String triggerKind = "NONE";
		Long triggerAtNanos = null;
		String terminal = trace.outcome().name();
		if (trace.outcome() == StudyProtocol.Outcome.CANCELLED) {
			if (!"TARGET".equals(trace.memberId()) || trace.blockId() == null) {
				throw new IllegalStateException("cancelled timing trace identity drift");
			}
			if (trace.blockId().endsWith("|EXPLICIT_CANCEL")) {
				triggerKind = "EXPLICIT_CANCEL";
				terminal = "CANCELLED";
			}
			else if (trace.blockId().endsWith("|DEADLINE_ZERO")) {
				triggerKind = "DEADLINE";
				terminal = "DEADLINE";
			}
			else {
				throw new IllegalStateException("cancelled timing trigger drift");
			}
			triggerAtNanos = Math.addExact(offerAtNanos, TRIGGER_OFFSET_NANOS);
		}
		return new Request(
				trace.traceOrdinal(), trace.route().id(), offerAtNanos,
				triggerKind, triggerAtNanos, terminal);
	}

	private static String sha256(byte[] value) {
		try {
			return HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(value));
		}
		catch (java.security.NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	record Request(
			int requestOrdinal,
			String route,
			long offerAtNanos,
			String triggerKind,
			Long triggerAtNanos,
			String expectedTerminalClass) {

		Request {
			if (requestOrdinal < 0 || offerAtNanos < 0 || route == null
					|| triggerKind == null || expectedTerminalClass == null) {
				throw new IllegalArgumentException("invalid timing projection request");
			}
			boolean none = "NONE".equals(triggerKind);
			if (none != (triggerAtNanos == null)) {
				throw new IllegalArgumentException("timing trigger nullability drift");
			}
		}

		StudyProtocol.Route protocolRoute() {
			return java.util.Arrays.stream(StudyProtocol.Route.values())
					.filter(value -> value.id().equals(this.route))
					.findFirst().orElseThrow();
		}
	}

	private record Projection(
			byte[] bytes, String digest, Map<String, List<Request>> requests) {
	}
}
