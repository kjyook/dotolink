package com.pinpop.placeresolution.infrastructure.diagnostics;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.SchemaVerdict;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV2;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PrivatePlaceExtractionDiagnosticsTest {
	@TempDir Path root;

	@org.junit.jupiter.api.BeforeEach void canonicalDirectory() throws Exception { root = root.toRealPath(); }

	@Test void keepsBusinessEvidenceButMasksContactsAndOmitsUnknownFields() {
		var projected = DiagnosticProjection.parse("""
			{"places":[{"placeName":{"value":"이얼즈 킷사","evidenceQuote":"이얼즈 킷사 @years.daegu"},
			"addressHint":{"value":"대구 중구 달구벌대로447길 43 1층","evidenceQuote":"대구 중구 달구벌대로447길 43 1층"},
			"keywords":[{"text":"2만원","evidenceQuote":"마라 바지락이 2만원"}],
			"summary":{"value":"전화 010-1234-5678 https://example.com secret=ABC 이메일 a@example.com","evidenceQuotes":[]},
			"password":"never-copy","unknown":"never-copy"}]}
			""");
		assertThat(projected.state()).isEqualTo("PARTIAL");
		assertThat(projected.omitted()).isGreaterThanOrEqualTo(2);
		String json = projected.value().toString();
		assertThat(json).contains("이얼즈 킷사", "447길 43 1층", "2만원", "[REDACTED]")
				.doesNotContain("years.daegu", "010-1234", "example.com", "ABC", "never-copy", "password", "unknown");
	}

	@Test void masksInternationalAndVirtualNumbersAndRejectsWrongElementOrPathShapes() {
		var projected = DiagnosticProjection.parse("""
			{"places":["never-copy", {"placeName":{"value":"카페", "evidenceQuote":"카페", "places":[]},
			"summary":{"value":"+82 10-1234-5678, 0507-1234-5678, 02-123-4567", "evidenceQuotes":[42, "전화"]},
			"keywords":[{"text":"콘센트", "evidenceQuote":"콘센트"}, "never-copy"]}]}
			""");
		assertThat(projected.state()).isEqualTo("PARTIAL");
		assertThat(projected.redacted()).isEqualTo(1);
		assertThat(projected.value().toString()).contains("콘센트", "[REDACTED]")
				.doesNotContain("never-copy", "1234", "02-123", "42");
		assertThat(projected.value().path("places")).hasSize(1);
		assertThat(projected.value().path("places").get(0).path("placeName").has("places")).isFalse();
	}

	@Test void rejectsDuplicateMalformedAndOversizedWithoutRawFallback() {
		assertThat(DiagnosticProjection.parse("{\"places\":[],\"places\":[]}").omission())
				.isEqualTo(PlaceExtractionDiagnostics.Omission.DUPLICATE_KEY);
		assertThat(DiagnosticProjection.parse("secret not JSON").value()).isNull();
		assertThat(DiagnosticProjection.parse(" ".repeat(131073)).omission())
				.isEqualTo(PlaceExtractionDiagnostics.Omission.SIZE_LIMIT);
		assertThat(DiagnosticProjection.parse("{\"places\":" + "[".repeat(40) + "0" + "]".repeat(40) + "}").value()).isNull();
	}

	@Test void flagOffDoesNotCreateFilesOrObservePayload() throws Exception {
		Path path = root.resolve("off");
		try (var sink = new PrivatePlaceExtractionDiagnostics(false, path.toString(), "API", Clock.systemUTC())) {
			assertThat(sink.open(new SourceContextProfileV2().extraction(), new byte[32]))
					.isSameAs(PlaceExtractionDiagnostics.Capture.NONE);
		}
		assertThat(path).doesNotExist();
	}

	@Test void writesPrivateJsonlWithOneRunIdAndNoPublicIdentifier() throws Exception {
		Path path = root.resolve("private");
		try (var sink = new PrivatePlaceExtractionDiagnostics(true, path.toString(), "WORKER", Clock.systemUTC())) {
			var capture = sink.open(new SourceContextProfileV2().extraction(), new byte[32]);
			assertThat(capture.enabled()).isTrue();
			capture.observe("{\"places\":[]}", SchemaVerdict.CONFORMS);
			capture.modelCompleted("SUCCEEDED");
			capture.modelCompleted("SUCCEEDED");
			capture.mapping("NO_CANDIDATE", null, List.of(), null);
			List<Path> files = List.of();
			for (int attempt = 0; attempt < 100; attempt++) {
				try (var stream = Files.list(path)) { files = stream.filter(p -> p.toString().endsWith(".jsonl")).toList(); }
				if (files.size() == 1 && Files.readAllLines(files.getFirst()).size() == 2) break;
				Thread.sleep(10);
			}
			assertThat(files).hasSize(1);
			var lines = Files.readAllLines(files.getFirst());
			assertThat(lines).hasSize(2);
			var first = DiagnosticProjection.JSON.readTree(lines.getFirst());
			var second = DiagnosticProjection.JSON.readTree(lines.getLast());
			assertThat(first.get("diagnosticId")).isEqualTo(second.get("diagnosticId"));
			assertThat(first.get("runtimeRole").stringValue()).isEqualTo("WORKER");
			assertThat(first.size()).isEqualTo(15);
			assertThat(Files.getPosixFilePermissions(path)).isEqualTo(PosixFilePermissions.fromString("rwx------"));
			assertThat(Files.getPosixFilePermissions(files.getFirst())).isEqualTo(PosixFilePermissions.fromString("rw-------"));
		}
	}

    @Test void recoveryKeepsLastObservedTextAndDoesNotConfuseCallbacksWithPhysicalAttempts() throws Exception {
        for (String finalStatus : List.of("SUCCEEDED", "TIMED_OUT", "TRANSPORT_FAILED", "INVALID_OUTPUT")) {
            Path path = root.resolve("recovery-" + finalStatus);
            var limits = new PrivatePlaceExtractionDiagnostics.Limits(64 * 1024, 64 * 1024,
                    1024 * 1024, java.time.Duration.ofDays(7), 8);
            try (var sink = new PrivatePlaceExtractionDiagnostics(true, path.toString(), "WORKER",
                    Clock.systemUTC(), limits, false)) {
                var capture = sink.open(new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3().extraction(), new byte[32]);
                capture.observe("{\"places\":[{\"placeName\":{\"value\":\"첫 응답\",\"evidenceQuote\":\"첫 응답\"}}]}", SchemaVerdict.SCHEMA_MISMATCH);
                if (finalStatus.equals("SUCCEEDED")) capture.observe("{\"places\":[]}", SchemaVerdict.CONFORMS);
                capture.modelCompleted(finalStatus);
                capture.observe("{\"places\":[{\"placeName\":{\"value\":\"늦은 응답\"}}]}", SchemaVerdict.CONFORMS);
                capture.modelCompleted("SUCCEEDED");
                sink.drainForTest();
                var lines = Files.readAllLines(jsonl(path).getFirst());
                assertThat(lines).hasSize(1);
                var record = DiagnosticProjection.JSON.readTree(lines.getFirst());
                var payload = record.path("payload");
                assertThat(record.path("status").asString()).isEqualTo(finalStatus);
                assertThat(payload.path("modelResponseSelection").asString()).isEqualTo("LAST_OBSERVED");
                assertThat(payload.path("observedResponseCount").asInt()).isEqualTo(finalStatus.equals("SUCCEEDED") ? 2 : 1);
                assertThat(payload.path("schemaVerdict").asString()).isEqualTo(finalStatus.equals("SUCCEEDED") ? "CONFORMS" : "SCHEMA_MISMATCH");
                assertThat(payload.path("modelJson").path("places")).hasSize(finalStatus.equals("SUCCEEDED") ? 0 : 1);
                assertThat(lines.getFirst()).doesNotContain("늦은 응답");
            }
        }
    }

    @Test void absentModelTextAndFirstHttpFailureNeverInventAResponseOrdinal() throws Exception {
        for (boolean observed : List.of(false, true)) {
            Path path = root.resolve("response-" + observed);
            var limits = new PrivatePlaceExtractionDiagnostics.Limits(64 * 1024, 64 * 1024,
                    1024 * 1024, java.time.Duration.ofDays(7), 8);
            try (var sink = new PrivatePlaceExtractionDiagnostics(true, path.toString(), "WORKER",
                    Clock.systemUTC(), limits, false)) {
                var capture = sink.open(new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3().extraction(), new byte[32]);
                // A first HTTP 503 has no model callback; only the recovered response is observed.
                if (observed) capture.observe("{\"places\":[]}", SchemaVerdict.CONFORMS);
                capture.modelCompleted(observed ? "SUCCEEDED" : "TIMED_OUT");
                sink.drainForTest();
                var payload = DiagnosticProjection.JSON.readTree(Files.readAllLines(jsonl(path).getFirst()).getFirst()).path("payload");
                assertThat(payload.path("observedResponseCount").asInt()).isEqualTo(observed ? 1 : 0);
                assertThat(payload.path("schemaVerdict").asString()).isEqualTo(observed ? "CONFORMS" : "NOT_EVALUATED");
                assertThat(payload.path("modelJson").isNull()).isEqualTo(!observed);
            }
        }
    }

	@Test void restartAndFlagOffStillDeleteExpiredFiles() throws Exception {
		Path path = root.resolve("retention");
		Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
		Instant first = Instant.parse("2026-09-01T00:00:00Z");
		Path expired = path.resolve("place-extraction-" + first.toEpochMilli() + "-00000000-0000-4000-8000-000000000000.jsonl");
		Files.writeString(expired, "{}\n");
		Files.setPosixFilePermissions(expired, PosixFilePermissions.fromString("rw-------"));
		try (var sink = new PrivatePlaceExtractionDiagnostics(false, path.toString(), "API",
				Clock.fixed(first.plusSeconds(7 * 86400), ZoneOffset.UTC))) {
			assertThat(expired).doesNotExist();
		}
	}

	@Test void queueOverflowDropsOnlyDiagnosticsAndKeepsTheSinkUsable() throws Exception {
		Path path = root.resolve("queue");
		var limits = new PrivatePlaceExtractionDiagnostics.Limits(64 * 1024, 64 * 1024,
				1024 * 1024, java.time.Duration.ofDays(7), 1);
		try (var sink = new PrivatePlaceExtractionDiagnostics(true, path.toString(), "API",
				Clock.systemUTC(), limits, false)) {
			var first = sink.open(new SourceContextProfileV2().extraction(), new byte[32]);
			var dropped = sink.open(new SourceContextProfileV2().extraction(), new byte[32]);
			first.modelCompleted("SUCCEEDED");
			dropped.modelCompleted("SUCCEEDED");
			assertThat(sink.healthyForTest()).isTrue();
			assertThat(sink.open(new SourceContextProfileV2().extraction(), new byte[32]).enabled()).isTrue();
			sink.drainForTest();
			assertThat(jsonl(path)).singleElement().satisfies(file -> {
				try { assertThat(Files.readAllLines(file)).hasSize(1); }
				catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
			});
		}
	}

	@Test void idleDayBoundaryClosesTheActiveFileAndDiskCapIsMaintained() throws Exception {
		Path path = root.resolve("rotation");
		var clock = new MutableClock(Instant.parse("2026-09-20T23:59:00Z"));
		var limits = new PrivatePlaceExtractionDiagnostics.Limits(64 * 1024, 64 * 1024,
				1024 * 1024, java.time.Duration.ofDays(7), 8);
		try (var sink = new PrivatePlaceExtractionDiagnostics(true, path.toString(), "WORKER", clock, limits, false)) {
			sink.open(new SourceContextProfileV2().extraction(), new byte[32]).modelCompleted("SUCCEEDED");
			sink.drainForTest();
			assertThat(sink.activeForTest()).isTrue();
			clock.set(Instant.parse("2026-09-21T00:01:00Z"));
			sink.maintainForTest();
			assertThat(sink.activeForTest()).isFalse();
			sink.open(new SourceContextProfileV2().extraction(), new byte[32]).modelCompleted("SUCCEEDED");
			sink.drainForTest();
			assertThat(jsonl(path)).hasSize(2);
			assertThat(jsonl(path).stream().mapToLong(file -> {
				try { return Files.size(file); }
				catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
			}).sum()).isLessThanOrEqualTo(limits.diskCap());
		}
	}

	@Test void permissionDiskAndCleanupFailuresDisableOnlyFutureDiagnostics() throws Exception {
		Path permissionPath = root.resolve("permission");
		var ordinary = new PrivatePlaceExtractionDiagnostics.Limits(64 * 1024, 64 * 1024,
				1024 * 1024, java.time.Duration.ofDays(7), 8);
		try (var sink = new PrivatePlaceExtractionDiagnostics(true, permissionPath.toString(), "API",
				Clock.systemUTC(), ordinary, false)) {
			sink.open(new SourceContextProfileV2().extraction(), new byte[32]).modelCompleted("SUCCEEDED");
			sink.drainForTest();
			Files.setPosixFilePermissions(jsonl(permissionPath).getFirst(), PosixFilePermissions.fromString("rw-r--r--"));
			sink.open(new SourceContextProfileV2().extraction(), new byte[32]).modelCompleted("SUCCEEDED");
			sink.drainForTest();
			assertThat(sink.healthyForTest()).isFalse();
			assertThat(sink.open(new SourceContextProfileV2().extraction(), new byte[32]))
					.isSameAs(PlaceExtractionDiagnostics.Capture.NONE);
		}

		Path diskPath = root.resolve("disk");
		var oneByteDisk = new PrivatePlaceExtractionDiagnostics.Limits(64 * 1024, 64 * 1024,
				1, java.time.Duration.ofDays(7), 8);
		try (var sink = new PrivatePlaceExtractionDiagnostics(true, diskPath.toString(), "API",
				Clock.systemUTC(), oneByteDisk, false)) {
			sink.open(new SourceContextProfileV2().extraction(), new byte[32]).modelCompleted("SUCCEEDED");
			sink.drainForTest();
			assertThat(sink.healthyForTest()).isFalse();
			assertThat(jsonl(diskPath)).isEmpty();
		}

		Path cleanupPath = root.resolve("cleanup");
		try (var sink = new PrivatePlaceExtractionDiagnostics(true, cleanupPath.toString(), "API",
				Clock.systemUTC(), ordinary, false)) {
			Path malformed = cleanupPath.resolve("place-extraction-invalid.jsonl");
			Files.writeString(malformed, "{}\n");
			Files.setPosixFilePermissions(malformed, PosixFilePermissions.fromString("rw-------"));
			sink.maintainForTest();
			assertThat(sink.healthyForTest()).isFalse();
		}
	}

	private static List<Path> jsonl(Path directory) throws Exception {
		try (var files = Files.list(directory)) {
			return files.filter(file -> file.toString().endsWith(".jsonl")).toList();
		}
	}

	private static final class MutableClock extends Clock {
		private Instant instant;
		private MutableClock(Instant instant) { this.instant = instant; }
		void set(Instant value) { this.instant = value; }
		@Override public ZoneId getZone() { return ZoneOffset.UTC; }
		@Override public Clock withZone(ZoneId zone) { return this; }
		@Override public Instant instant() { return this.instant; }
	}
    @Test void lookupPassUsesTheSameCaptureIdAndOnlyClosedNumbersAndEnums() throws Exception {
        Path path=root.resolve("lookup");
        try(var sink=new PrivatePlaceExtractionDiagnostics(true,path.toString(),"WORKER",Clock.systemUTC())) {
            var capture=sink.open(new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3().extraction(),new byte[32]);
            capture.namedLookupPass(new PlaceExtractionDiagnostics.NamedLookupPass(3,1,PlaceExtractionDiagnostics.NamedQueryBasis.EXPLICIT_CITY,
                    2,1,java.util.Map.of(PlaceExtractionDiagnostics.NamedRejectionReason.NAME_MISMATCH,1)));
            capture.namedLookupPass(new PlaceExtractionDiagnostics.NamedLookupPass(3,2,PlaceExtractionDiagnostics.NamedQueryBasis.NAME_ONLY,
                    1,1,java.util.Map.of()));
            List<Path> files=List.of();
            for(int attempt=0;attempt<100;attempt++) {
                try(var stream=Files.list(path)){files=stream.filter(p->p.toString().endsWith(".jsonl")).toList();}
                if(files.size()==1&&Files.readAllLines(files.getFirst()).size()==2)break;
                Thread.sleep(10);
            }
            assertThat(files).hasSize(1);var lines=Files.readAllLines(files.getFirst());assertThat(lines).hasSize(2);
            for(String line:lines){
                var record=DiagnosticProjection.JSON.readTree(line);
                assertThat(record.path("diagnosticId").asString()).isEqualTo(capture.diagnosticId());
                assertThat(record.path("event").asString()).isEqualTo("NAMED_LOOKUP_PASS");
                assertThat(record.path("payload").path("branchPolicy").asString()).isEqualTo("NOT_APPLIED");
                assertThat(record.path("payload").path("entryOrdinal").asInt()).isEqualTo(3);
                assertThat(record.path("payloadState").asString()).isEqualTo("COMPLETE");
                assertThat(line).doesNotContain("caption","query\"","헤이트커피","페이지커피","token","addressEvidence");
            }
        }
    }

}
