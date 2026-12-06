package com.pinpop.support.api;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.support.application.port.in.SupportUseCases;
import com.pinpop.support.application.port.in.SupportValues;
import com.pinpop.announcements.api.AnnouncementWire;
import com.pinpop.announcements.application.port.in.AnnouncementValues;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Every W1 wire fixture now executes the actual production codec/value path. */
class SupportProductionWireTest {
    private final SupportWire support=new SupportWire();private final AnnouncementWire notices=new AnnouncementWire();
    @TestFactory Stream<DynamicTest> actualCodecConsumesAllSharedFixtures() throws Exception {
        var fixtures=JsonMapper.builder().build().readTree(Files.readString(Path.of("../frontend/packages/shared/src/support/fixtures/wire-v1.json")));
        var tests=new ArrayList<DynamicTest>();
        for(var v:fixtures.get("mutations")) tests.add(DynamicTest.dynamicTest("actual mutation "+v.get("name").asString(),()->{
            if(!v.get("accepted").asBoolean()) assertThatThrownBy(()->mutation(v)).isInstanceOf(RuntimeException.class);
            else { String canonical=mutation(v);assertThat(canonical).isEqualTo(v.get("canonical").asString());assertThat(HexFormat.of().formatHex(SupportValues.fingerprint(canonical))).isEqualTo(v.get("sha256").asString()); }
        }));
        for(var v:fixtures.get("decode")) tests.add(DynamicTest.dynamicTest("actual decode "+v.get("name").asString(),()->{
            byte[] bytes=HexFormat.of().parseHex(v.get("hex").asString());int cap=v.get("cap").asInt();
            if(v.get("accepted").asBoolean()) { support.decode(bytes,cap);notices.decode(bytes,cap); }
            else { assertThatThrownBy(()->support.decode(bytes,cap)).isInstanceOf(RuntimeException.class);assertThatThrownBy(()->notices.decode(bytes,cap)).isInstanceOf(RuntimeException.class); }
        }));
        for(var v:fixtures.get("texts")) tests.add(DynamicTest.dynamicTest("actual text "+v.get("name").asString(),()->{
            var field=SupportUseCases.Field.valueOf(v.get("field").asString().toUpperCase(java.util.Locale.ROOT));
            if(v.get("expected").isNull()) assertThatThrownBy(()->SupportValues.text(v.get("value").asString(),field,v.get("limit").asInt())).isInstanceOf(RuntimeException.class);
            else assertThat(SupportValues.text(v.get("value").asString(),field,v.get("limit").asInt())).isEqualTo(v.get("expected").asString());
        }));
        for(var v:fixtures.get("cursors")) tests.add(DynamicTest.dynamicTest("actual cursor "+v.get("name").asString(),()->{
            if(v.get("accepted").asBoolean()) cursor(v);else assertThatThrownBy(()->cursor(v)).isInstanceOf(RuntimeException.class);
        }));
        for(var v:fixtures.get("keys")) tests.add(DynamicTest.dynamicTest("actual key "+v.get("name").asString(),()->{
            if(v.get("expected").asString().equals("REJECTED")) assertThatThrownBy(()->new SupportUseCases.Key(v.get("key").asString())).isInstanceOf(RuntimeException.class);
            else assertThat(SupportValues.keyTime(new SupportUseCases.Key(v.get("key").asString()),Instant.ofEpochMilli(v.get("now").asLong()),v.get("receipt").asBoolean()).name()).isEqualTo(v.get("expected").asString());
        }));
        assertThat(tests).hasSize(54);return tests.stream();
    }
    @Test void httpOutcomePreservesWireBytesAndHeadersForUserQuotaAndTypedFailures() {
        var rate = support.failure(new SupportUseCases.Failure(SupportUseCases.Code.RATE_LIMITED, null, 60L));
        assertThat(((com.pinpop.support.application.port.in.HttpOutcome) rate).httpOutcome())
            .isEqualTo(com.pinpop.support.application.port.in.HttpOutcome.Result.EXCLUDED);
        assertThat(rate.getStatusCode().value()).isEqualTo(429);
        assertThat(rate.getHeaders().getFirst("Retry-After")).isEqualTo("60");
        assertThat(rate.getBody()).isEqualTo(support.bytes(SupportWire.object(
            "schemaVersion", 1, "code", "RATE_LIMITED", "field", null)));
        assertThat(rate.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        assertThat(rate.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
        var unavailable = support.failure(new SupportUseCases.Failure(SupportUseCases.Code.TEMPORARILY_UNAVAILABLE));
        assertThat(((com.pinpop.support.application.port.in.HttpOutcome) unavailable).httpOutcome())
            .isEqualTo(com.pinpop.support.application.port.in.HttpOutcome.Result.BAD);
        assertThat(unavailable.getStatusCode().value()).isEqualTo(503);
        var conflict = notices.failure(new com.pinpop.announcements.application.port.in.AnnouncementUseCases.Failure(
            com.pinpop.announcements.application.port.in.AnnouncementUseCases.Code.REVISION_CONFLICT));
        assertThat(((com.pinpop.announcements.application.port.in.HttpOutcome) conflict).httpOutcome())
            .isEqualTo(com.pinpop.announcements.application.port.in.HttpOutcome.Result.EXCLUDED);
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(conflict.getBody()).isEqualTo(notices.bytes(AnnouncementWire.object(
            "schemaVersion", 1, "code", "REVISION_CONFLICT", "field", null)));
        var success = notices.response(200, java.util.Map.of("items", java.util.List.of()));
        assertThat(((com.pinpop.announcements.application.port.in.HttpOutcome) success).httpOutcome())
            .isEqualTo(com.pinpop.announcements.application.port.in.HttpOutcome.Result.GOOD);
    }
    private String mutation(JsonNode v) {
        String action=v.get("action").asString();var req=new MockHttpServletRequest("POST","/api/v1/support/tickets");req.setContentType("application/json");req.setContent(v.get("raw").asString().getBytes(StandardCharsets.UTF_8));
        if(action.endsWith("ANNOUNCEMENT")) {
            boolean create=action.equals("CREATE_ANNOUNCEMENT");var fields=create?Set.of("schemaVersion","category","title","body","pinned","status"):Set.of("schemaVersion","category","title","body","pinned","status","expectedRevision");
            var n=notices.body(req,fields);return create?AnnouncementValues.canonical(notices.write(n,true)):AnnouncementValues.canonical(notices.update(n));
        }
        if(action.equals("CREATE_TICKET")) return SupportValues.canonical(support.create(support.body(req,Set.of("schemaVersion","category","title","body","diagnostics"))));
        if(action.equals("PUBLISH_REPLY")) return SupportValues.canonical(new SupportUseCases.ReplyWrite(support.text(support.body(req,Set.of("schemaVersion","body")),"body",SupportUseCases.Field.BODY)));
        support.body(req,Set.of("schemaVersion"));return SupportValues.canonicalEmpty();
    }
    private void cursor(JsonNode v) {
        String kind=v.get("kind").asString();var params=new HashMap<String,String>();params.put("cursor",v.get("value").asString());
        var filters=v.get("filters");for(String key:filters.propertyNames()) if(!filters.get(key).isNull()) params.put(key,filters.get(key).asString());
        if(kind.contains("announcements")) notices.query(params,kind.startsWith("operator"));else support.query(params,kind.startsWith("operator"));
    }
    @Test void boundedEnvelopeRetainsDuplicateQueryAndMediaAuthority() {
        var req=new MockHttpServletRequest("GET","/api/v1/support/tickets");req.setQueryString("pageSize=1&pageSize=2");assertThatThrownBy(()->support.envelope(req,Set.of("pageSize"))).isInstanceOf(SupportUseCases.Failure.class);
        req.setQueryString("pageSize=%C0%AF");assertThatThrownBy(()->support.envelope(req,Set.of("pageSize"))).isInstanceOf(SupportUseCases.Failure.class);
        req.setQueryString(null);req.setContent(new byte[]{1});assertThatThrownBy(()->support.envelope(req,Set.of())).isInstanceOf(SupportUseCases.Failure.class);
        var post=new MockHttpServletRequest("POST","/api/v1/support/tickets");post.setContentType("text/plain");post.setContent("{}".getBytes(StandardCharsets.UTF_8));assertThatThrownBy(()->support.body(post,Set.of("schemaVersion"))).isInstanceOf(SupportUseCases.Failure.class);
        post.setContentType("application/json");post.setContent(new byte[131073]);assertThatThrownBy(()->support.body(post,Set.of("schemaVersion"))).isInstanceOf(SupportUseCases.Failure.class);
    }
}
