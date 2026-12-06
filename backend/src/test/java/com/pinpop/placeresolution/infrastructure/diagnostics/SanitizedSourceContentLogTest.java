package com.pinpop.placeresolution.infrastructure.diagnostics;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.SchemaVerdict;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import static org.assertj.core.api.Assertions.assertThat;

class SanitizedSourceContentLogTest {
    @TempDir Path temp;
    @Test void ordinaryLogKeepsPlaceEvidenceButMasksCredentialsAndPreventsMultilineInjection() throws Exception {
        var logger=(Logger)LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender=new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            var log=new SanitizedSourceContentLog("00000000-0000-4000-8000-000000000000");
            log.caption("키츠네\n대구 중구 달구벌대로 10\n#카페 api_key=caption-secret Authorization: Bearer bearer-secret\nforged-log-line");
            log.model("""
                    {"places":[{"placeName":{"value":"키츠네","evidenceQuote":"키츠네"}}],
                     "extra":{"apiKey":"json-api-secret","access_token":"json-token-secret","nested":[{"password":"json-password-secret"}]},
                     "source":"키츠네 #카페","authorization":"Bearer json-bearer-secret"}
                    """);
            assertThat(appender.list).hasSize(2);
            String all=appender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining());
            assertThat(all).contains("키츠네","달구벌대로 10","#카페","evidenceQuote","[REDACTED]")
                    .doesNotContain("caption-secret","bearer-secret","json-api-secret","json-token-secret","json-password-secret","json-bearer-secret");
            assertThat(appender.list).allSatisfy(event->assertThat(event.getFormattedMessage()).doesNotContain("\n","\r"));
            var caption=record(appender.list.get(0)); var model=record(appender.list.get(1));
            assertThat(caption.path("diagnosticId")).isEqualTo(model.path("diagnosticId"));
            assertThat(model.path("modelAttempt").isNull()).isTrue();
            assertThat(model.path("responseOrdinal").asInt()).isOne();
            assertThat(model.path("contentState").asString()).isEqualTo("SANITIZED");
        } finally { logger.detachAppender(appender); appender.stop(); }
    }
    @Test void everyObservedResponseHasItsOwnOrdinalWhileMalformedAndOversizeHaveNoRawFallback() {
        var logger=(Logger)LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender=new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            var log=new SanitizedSourceContentLog("00000000-0000-4000-8000-000000000001");
            log.model("{\"places\":[]}");log.model("{\"places\":[],\"extra\":\"두번째 응답\"}");
            log.model("bad JSON with leaked-secret");log.caption("x".repeat(16_385));
            assertThat(appender.list).hasSize(4);
            assertThat(record(appender.list.get(1)).path("responseOrdinal").asInt()).isEqualTo(2);
            assertThat(record(appender.list.get(1)).path("content").asString()).contains("두번째 응답");
            assertThat(appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList())
                    .noneMatch(value->value.contains("leaked-secret")||value.contains("x".repeat(32)));
            assertThat(record(appender.list.get(3)).path("omissionReason").asString()).isEqualTo("SIZE_LIMIT");
            log.cacheHit();
            assertThat(record(appender.list.getLast()).path("omissionReason").asString()).isEqualTo("CACHE_HIT");
        } finally { logger.detachAppender(appender); appender.stop(); }
    }
    @Test void existingConstructorNeverAddsContentAndExplicitOptInUsesSameCaptureId() throws Exception {
        var logger=(Logger)LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender=new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            for(boolean enabled:List.of(false,true)) {
                Path directory=temp.toRealPath().resolve(enabled?"on":"off");
                try(var sink=new PrivatePlaceExtractionDiagnostics(true,directory.toString(),"WORKER",Clock.systemUTC(),enabled)) {
                    var capture=sink.open(new SourceContextProfileV3().extraction(),new byte[32]);
                    capture.sourceCaption("키츠네");capture.sourceCaption("중복 caption");
                    capture.observe("{\"places\":[]}",SchemaVerdict.CONFORMS);
                    capture.observe("{\"places\":[]}",SchemaVerdict.CONFORMS);
                    capture.modelCompleted("SUCCEEDED");
                    if(!enabled)assertThat(appender.list).isEmpty();
                    else {
                        assertThat(appender.list).hasSize(3);
                        assertThat(appender.list).allSatisfy(event->assertThat(record(event).path("diagnosticId").asString()).isEqualTo(capture.diagnosticId()));
                    }
                }
            }
        } finally { logger.detachAppender(appender); appender.stop(); }
    }
    @Test void contentLoggingIsIndependentOfPrivateFileFlagAndDirectoryHealth() throws Exception {
        var logger=(Logger)LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender=new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            for(boolean privateEnabled:List.of(false,true)) for(boolean contentEnabled:List.of(false,true)) {
                appender.list.clear();
                try(var sink=new PrivatePlaceExtractionDiagnostics(privateEnabled,null,"WORKER",Clock.systemUTC(),contentEnabled)) {
                    var capture=sink.open(new SourceContextProfileV3().extraction(),new byte[32]);
                    capture.sourceCaption("키츠네");
                    capture.observe("{\"places\":[]}",SchemaVerdict.CONFORMS);
                    assertThat(appender.list).hasSize(contentEnabled?2:0);
                    assertThat(capture.enabled()).isEqualTo(contentEnabled);
                }
            }
        } finally { logger.detachAppender(appender); appender.stop(); }
    }
    @Test void prefixedCredentialKeysInUnknownNestedArraysAreAlsoMasked() {
        var logger=(Logger)LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender=new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            new SanitizedSourceContentLog("00000000-0000-4000-8000-000000000003").model("""
                    {"extra":[{"api_token":"short-token-sentinel","X-API-Key":"short-key-sentinel",
                    "X-Naver-Client-Secret":"short-secret-sentinel","customCredentialValue":"credential-sentinel",
                    "businessName":"동문동 소주방","address":"대구 중구 교동 10"}]}
                    """);
            assertThat(appender.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                    .contains("동문동 소주방","교동 10","[REDACTED]")
                    .doesNotContain("short-token-sentinel","short-key-sentinel","short-secret-sentinel","credential-sentinel"));
        } finally { logger.detachAppender(appender); appender.stop(); }
    }
    @Test void duplicateKeysAndTrailingTokensNeverFallBackToRawContent() {
        var logger=(Logger)LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender=new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            var log=new SanitizedSourceContentLog("00000000-0000-4000-8000-000000000002");
            log.model("{\"value\":\"first-secret\",\"value\":\"second-secret\"}");
            log.model("{} trailing-secret");
            assertThat(appender.list).hasSize(2);
            assertThat(appender.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("OMITTED").doesNotContain("first-secret","second-secret","trailing-secret"));
        } finally { logger.detachAppender(appender); appender.stop(); }
    }
    @Test void shortAssignmentValuesDepthAndLoggerFailureCannotEscapeTheBoundedProjection() {
        var logger=(Logger)LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender=new ListAppender<ILoggingEvent>();appender.start();logger.addAppender(appender);
        try {
            var log=new SanitizedSourceContentLog("00000000-0000-4000-8000-000000000004");
            log.caption("키츠네 X-API-Key=q X-Naver-Client-Id=z db_dsn=r Bearer b\n대구 중구");
            String value=record(appender.list.getFirst()).path("content").asString();
            assertThat(value).contains("키츠네","대구 중구").doesNotContain("=q","=z","=r","Bearer b");
            log.model("{\"x\":"+"[".repeat(40)+"\"deep-secret\""+"]".repeat(40)+"}");
            log.model("{\"x\":\""+"가".repeat(44000)+"\"}");
            assertThat(appender.list).hasSize(3);
            assertThat(appender.list.get(1).getFormattedMessage()).contains("OMITTED").doesNotContain("deep-secret");
            assertThat(appender.list.get(2).getFormattedMessage()).contains("SIZE_LIMIT").doesNotContain("가가가");
            var broken=new ch.qos.logback.core.AppenderBase<ILoggingEvent>() {
                @Override protected void append(ILoggingEvent event) { throw new IllegalStateException("synthetic logger failure"); }
            };
            broken.start();logger.addAppender(broken);
            try { org.assertj.core.api.Assertions.assertThatCode(()->log.model("{\"places\":[]}")).doesNotThrowAnyException(); }
            finally { logger.detachAppender(broken);broken.stop(); }
        } finally {logger.detachAppender(appender);appender.stop();}
    }
    @Test void nestedQuotedAssignmentsCannotHideSecretsInCaptionsOrModelStringLeaves() {
        var logger = (Logger) LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender = new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            for (String text : List.of(
                    "note=\"X-API-Key=q\"",
                    "note=\"here KEY=q\"",
                    "note=\"here Key=q\"",
                    "note=\"db_dsn=short-sentinel\"",
                    "note='password=short-sentinel'",
                    "note=\"nested='X-API-Key=short-sentinel'\"",
                    "note=\"{\\\"api_key\\\":\\\"short-sentinel\\\"}\"",
                    "note=\"{\\\"api_key\\\":\\\"short sentinel with spaces\\\"}\"",
                    "note=\"{\\\"api_key\\\":\\\"short-sentinel\\\",\\\"db_dsn\\\":\\\"next-sentinel\\\"}\"",
                    "note=\"{\\\\\\\"api_key\\\\\\\":\\\\\\\"short-sentinel\\\\\\\"}\"")) {
                appender.list.clear();
                var log = new SanitizedSourceContentLog("00000000-0000-4000-8000-000000000005");
                log.caption("키츠네\n" + text + "\n대구 중구");
                log.model(DiagnosticProjection.JSON.writeValueAsString(java.util.Map.of("note", text, "place", "키츠네")));
                assertThat(appender.list).hasSize(2);
                assertThat(appender.list).allSatisfy(event -> {
                    assertThat(event.getFormattedMessage()).doesNotContain("=q", "short-sentinel", "next-sentinel", "short sentinel with spaces");
                    assertThat(record(event).path("content").asString()).contains("키츠네", "[REDACTED]");
                    assertThat(record(event).path("contentState").asString()).isEqualTo("SANITIZED");
                });
                assertThat(record(appender.list.getFirst()).path("content").asString()).contains("대구 중구");
            }
        } finally { logger.detachAppender(appender); appender.stop(); }
    }

    @Test void ambiguousSecretQuotationOmitsTheContentInsteadOfCopyingARawTail() {
        var logger = (Logger) LoggerFactory.getLogger(SanitizedSourceContentLog.class);
        var appender = new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            for (String text : List.of("note=\"api_key='unclosed-secret", "note=\"api_key=\\\"unclosed-secret",
                    "token={\"value\":\"q\"}", "note=\"token=[\\\"q\\\",\\\"r\\\"]\"")) {
                var log = new SanitizedSourceContentLog("00000000-0000-4000-8000-000000000006");
                log.caption(text);
                log.model(DiagnosticProjection.JSON.writeValueAsString(java.util.Map.of("note", text)));
            }
            assertThat(appender.list).hasSize(8).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain("unclosed-secret");
                assertThat(record(event).path("content").isNull()).isTrue();
                assertThat(record(event).path("omissionReason").asString()).isEqualTo("REDACTION_FAILED");
            });
        } finally { logger.detachAppender(appender); appender.stop(); }
    }
    private static tools.jackson.databind.JsonNode record(ILoggingEvent event) {
        return DiagnosticProjection.JSON.readTree(event.getFormattedMessage().substring("place_extraction_content ".length()));
    }
}
