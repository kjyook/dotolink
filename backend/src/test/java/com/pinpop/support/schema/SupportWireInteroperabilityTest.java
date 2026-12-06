package com.pinpop.support.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Test-only independent Java contract oracle. W2 must apply these fixtures to its actual HTTP codec. */
class SupportWireInteroperabilityTest {
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();
    private static final Pattern EDGE = Pattern.compile("^[\\x{0009}-\\x{000D}\\x{0020}\\x{00A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}]+|[\\x{0009}-\\x{000D}\\x{0020}\\x{00A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}]+$");
    private static final String UUID4="[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    @TestFactory Stream<DynamicTest> sharedWireFixturesAgreeWithIndependentJavaRules() throws Exception {
        var fixtures=JSON.readTree(Files.readString(Path.of("../frontend/packages/shared/src/support/fixtures/wire-v1.json")));
        var tests=new ArrayList<DynamicTest>();
        for(var v:fixtures.get("mutations"))tests.add(DynamicTest.dynamicTest("mutation "+v.get("name").asString(),()->{
            if(!v.get("accepted").asBoolean())assertThatThrownBy(()->mutation(v.get("action").asString(),decode(v.get("raw").asString().getBytes(StandardCharsets.UTF_8),131072))).isInstanceOf(Exception.class);
            else {
                String canonical=mutation(v.get("action").asString(),decode(v.get("raw").asString().getBytes(StandardCharsets.UTF_8),131072));
                assertThat(canonical).isEqualTo(v.get("canonical").asString());
                assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)))).isEqualTo(v.get("sha256").asString());
            }
        }));
        for(var v:fixtures.get("decode"))tests.add(DynamicTest.dynamicTest("decode "+v.get("name").asString(),()->{
            if(v.get("accepted").asBoolean())decode(HexFormat.of().parseHex(v.get("hex").asString()),v.get("cap").asInt());
            else assertThatThrownBy(()->decode(HexFormat.of().parseHex(v.get("hex").asString()),v.get("cap").asInt())).isInstanceOf(Exception.class);
        }));
        for(var v:fixtures.get("texts"))tests.add(DynamicTest.dynamicTest("text "+v.get("name").asString(),()->{
            if(v.get("expected").isNull())assertThatThrownBy(()->text(v.get("value"),v.get("field").asString(),v.get("limit").asInt())).isInstanceOf(Exception.class);
            else assertThat(text(v.get("value"),v.get("field").asString(),v.get("limit").asInt())).isEqualTo(v.get("expected").asString());
        }));
        for(var v:fixtures.get("cursors"))tests.add(DynamicTest.dynamicTest("cursor "+v.get("name").asString(),()->{
            if(v.get("accepted").asBoolean())cursor(v);else assertThatThrownBy(()->cursor(v)).isInstanceOf(Exception.class);
        }));
        for(var v:fixtures.get("keys"))tests.add(DynamicTest.dynamicTest("key "+v.get("name").asString(),()->{
            if(v.get("expected").asString().equals("REJECTED"))assertThatThrownBy(()->key(v)).isInstanceOf(Exception.class);
            else assertThat(key(v)).isEqualTo(v.get("expected").asString());
        }));
        assertThat(tests).hasSize(54);return tests.stream();
    }
    private static JsonNode decode(byte[] bytes,int cap) throws Exception {
        require(bytes.length<=cap);
        String raw=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        try(var parser=JSON.createParser(raw)) {
            var value=JSON.readTree(parser);require(value!=null&&parser.nextToken()==null);scalars(value);return value;
        }
    }
    private static void scalars(JsonNode value) {
        if(value.isString())unicode(value.asString());
        if(value.isNumber())require(Double.isFinite(value.asDouble()));
        if(value.isObject())for(String name:value.propertyNames()){unicode(name);scalars(value.get(name));}
        else if(value.isArray())for(var member:value)scalars(member);
    }
    private static void unicode(String value) {
        for(int i=0;i<value.length();i++) {
            char c=value.charAt(i);
            if(Character.isHighSurrogate(c)){require(i+1<value.length()&&Character.isLowSurrogate(value.charAt(++i)));}
            else require(!Character.isLowSurrogate(c));
        }
    }
    private static String text(JsonNode value,String field,int cap) {
        require(value!=null&&value.isString());String s=value.asString();unicode(s);
        s=EDGE.matcher(s.replace("\r\n","\n").replace('\r','\n')).replaceAll("");
        require(s.codePointCount(0,s.length())>=1&&s.codePointCount(0,s.length())<=cap);
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);require(!(c<=31||c>=127&&c<=159) || field.equals("body")&&(c=='\n'||c=='\t'));
            if(field.equals("title"))require(c!=0x2028&&c!=0x2029);
        }
        return s;
    }
    private static String mutation(String action,JsonNode input) {
        boolean ticket=action.equals("CREATE_TICKET"),reply=action.equals("PUBLISH_REPLY"),create=action.equals("CREATE_ANNOUNCEMENT"),update=action.equals("UPDATE_ANNOUNCEMENT");
        if(ticket)exact(input,"schemaVersion","category","title","body","diagnostics");
        else if(reply)exact(input,"schemaVersion","body");
        else if(create)exact(input,"schemaVersion","category","title","body","pinned","status");
        else if(update)exact(input,"schemaVersion","category","title","body","pinned","status","expectedRevision");
        else {require(Set.of("ACKNOWLEDGE_TICKET","RETRY_NOTIFICATION").contains(action));exact(input,"schemaVersion");}
        require(input.get("schemaVersion").isNumber()&&input.get("schemaVersion").asDouble()==1);
        var result=new LinkedHashMap<String,Object>();result.put("schemaVersion",1);
        if(ticket||create||update) {
            result.put("category",enumeration(input.get("category"),ticket?Set.of("BUG","USABILITY","SUGGESTION","OTHER"):Set.of("GENERAL","UPDATE","MAINTENANCE","INCIDENT")));
            result.put("title",text(input.get("title"),"title",80));
        }
        if(ticket||reply||create||update)result.put("body",text(input.get("body"),"body",create||update?10000:5000));
        if(ticket)result.put("diagnostics",diagnostics(input.get("diagnostics")));
        if(create||update) {
            require(input.get("pinned").isBoolean());result.put("pinned",input.get("pinned").asBoolean());
            String status=enumeration(input.get("status"),Set.of("DRAFT","PUBLISHED","WITHDRAWN"));require(!create||status.equals("DRAFT"));result.put("status",status);
            if(update)result.put("expectedRevision",integer(input.get("expectedRevision"),1,9007199254740991L));
        }
        return JSON.writeValueAsString(result);
    }
    private static Map<String,Object> diagnostics(JsonNode d) {
        if(d.isNull())return null;
        exact(d,"platform","appVersion","buildVersion","osMajor","screen");
        var result=new LinkedHashMap<String,Object>();
        result.put("platform",enumeration(d.get("platform"),Set.of("WEB","IOS","ANDROID")));
        for(String name:List.of("appVersion","buildVersion")) {
            var v=d.get(name);require(v.isNull()||v.isString()&&v.asString().matches("[A-Za-z0-9._+-]{1,40}"));result.put(name,v.isNull()?null:v.asString());
        }
        result.put("osMajor",d.get("osMajor").isNull()?null:integer(d.get("osMajor"),1,99));
        result.put("screen",enumeration(d.get("screen"),Set.of("MY_PAGE","MAP","ARCHIVE","PLACE_DETAIL","EXTRACTION","OTHER")));return result;
    }
    private static void cursor(JsonNode fixture) throws Exception {
        String value=fixture.get("value").asString(),kind=fixture.get("kind").asString();
        require(value.matches("[A-Za-z0-9_-]{1,1024}")&&value.length()%4!=1);byte[] bytes=Base64.getUrlDecoder().decode(value);
        require(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(value));var root=decode(bytes,1024);
        exact(root,"v","kind","filters","anchor");require(root.get("v").isNumber()&&root.get("v").asDouble()==1&&root.get("kind").asString().equals(kind));
        var f=root.get("filters");var wanted=fixture.get("filters");
        if(kind.equals("operator-tickets")) {
            exact(f,"category","reviewState","replyState");exact(wanted,"category","reviewState","replyState");
            nullableEnum(f.get("category"),Set.of("BUG","USABILITY","SUGGESTION","OTHER"));nullableEnum(f.get("reviewState"),Set.of("UNREVIEWED","REVIEWED"));nullableEnum(f.get("replyState"),Set.of("WAITING_FOR_REPLY","REPLIED"));
        }else if(kind.equals("operator-announcements")){exact(f,"status");exact(wanted,"status");nullableEnum(f.get("status"),Set.of("DRAFT","PUBLISHED","WITHDRAWN"));}
        else {require(Set.of("owner-tickets","announcements").contains(kind));exact(f);exact(wanted);}
        require(f.equals(wanted));var anchor=root.get("anchor");String time;
        if(kind.equals("announcements")){exact(anchor,"pinned","publishedAt","id");require(anchor.get("pinned").isBoolean());time="publishedAt";}
        else {time=kind.equals("operator-announcements")?"updatedAt":"receivedAt";exact(anchor,time,"id");}
        require(anchor.get("id").isString()&&anchor.get("id").asString().matches(UUID4));
        String timestamp=anchor.get(time).asString();require(timestamp.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z"));
        var format=new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter();require(format.format(Instant.parse(timestamp)).equals(timestamp));
    }
    private static String key(JsonNode fixture) {
        String key=fixture.get("key").asString();require(key.matches("support-v1\\.[0-9]{13}\\."+UUID4));
        long issued=Long.parseLong(key.split("\\.")[1]),now=fixture.get("now").asLong();
        if(now>=issued+86400000)return "EXPIRED";
        if(fixture.get("receipt").asBoolean())return "REPLAY";
        if(issued>now+120000)return "INVALID";
        return issued<now-600000?"EXPIRED":"NEW";
    }
    private static void nullableEnum(JsonNode value,Set<String> values){if(!value.isNull())enumeration(value,values);}
    private static String enumeration(JsonNode value,Set<String> values){require(value!=null&&value.isString()&&values.contains(value.asString()));return value.asString();}
    private static long integer(JsonNode value,long min,long max){require(value!=null&&value.isNumber()&&value.decimalValue().stripTrailingZeros().scale()<=0&&value.decimalValue().compareTo(java.math.BigDecimal.valueOf(min))>=0&&value.decimalValue().compareTo(java.math.BigDecimal.valueOf(max))<=0);return value.asLong();}
    private static void exact(JsonNode value,String... fields){require(value!=null&&value.isObject()&&Set.copyOf(value.propertyNames()).equals(Set.of(fields)));}
    private static void require(boolean value){if(!value)throw new IllegalArgumentException("Invalid synthetic support contract fixture");}
}
