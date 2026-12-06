package com.pinpop.announcements.api;

import com.pinpop.announcements.application.port.in.HttpOutcome;

import static com.pinpop.announcements.application.port.in.AnnouncementUseCases.*;
import com.pinpop.announcements.application.port.in.AnnouncementValues;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Feature-owned fatal UTF-8, exact shapes, closed cursor and bounded response codec. */
public final class AnnouncementWire {
    private static final int BODY_CAP=128*1024, RESPONSE_CAP=256*1024;
    private static final DateTimeFormatter TIME=new DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT);
    private final ObjectMapper mapper=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder().maxNestingDepth(16).maxStringLength(BODY_CAP).maxNumberLength(32).build()).build()).build();
    public Map<String,String> envelope(HttpServletRequest request,Set<String> allowed) {
        if(request.getHeader("Content-Encoding")!=null) throw new Failure(Code.UNSUPPORTED_MEDIA_TYPE);
        if(!request.getRequestURI().equals(request.getServletPath()) && !request.getServletPath().isEmpty()) throw new Failure(Code.INVALID_REQUEST);
        String raw=request.getRequestURI();
        if(raw.indexOf('%')>=0||raw.indexOf(';')>=0||raw.indexOf('\\')>=0||raw.contains("//")) throw new Failure(Code.INVALID_REQUEST);
        if("GET".equals(request.getMethod())) {
            try { if(request.getContentLengthLong()>0||request.getInputStream().read()!=-1) throw new Failure(Code.INVALID_REQUEST); }
            catch(IOException e) { throw new Failure(Code.INVALID_REQUEST); }
        }
        String query=request.getQueryString();var result=new HashMap<String,String>();
        if(query==null) return result;
        if(query.getBytes(StandardCharsets.UTF_8).length>2048) throw new Failure(Code.PAYLOAD_TOO_LARGE);
        if(query.isEmpty()) throw new Failure(Code.INVALID_REQUEST);
        for(String pair:query.split("&",-1)) {
            int split=pair.indexOf('=');if(split<1) throw new Failure(Code.INVALID_REQUEST);
            String name=decodeQuery(pair.substring(0,split)),value=decodeQuery(pair.substring(split+1));
            if(!allowed.contains(name)||result.putIfAbsent(name,value)!=null) throw new Failure(Code.INVALID_REQUEST);
        }
        return result;
    }
    private String decodeQuery(String value) {
        try {
            var bytes=new java.io.ByteArrayOutputStream();
            for(int i=0;i<value.length();i++) {
                char c=value.charAt(i);
                if(c=='%') { if(i+2>=value.length()) throw new IllegalArgumentException();int hi=Character.digit(value.charAt(++i),16),lo=Character.digit(value.charAt(++i),16);if(hi<0||lo<0) throw new IllegalArgumentException();bytes.write(hi*16+lo); }
                else { if(c>127) throw new IllegalArgumentException();bytes.write(c=='+'?' ':c); }
            }
            return utf8(bytes.toByteArray());
        } catch(RuntimeException e) { throw new Failure(Code.INVALID_REQUEST); }
    }
    public JsonNode body(HttpServletRequest request,Set<String> fields) {
        List<String> headers=Collections.list(request.getHeaders("Content-Type"));
        if(headers.size()!=1||!headers.getFirst().matches("(?i)application/json(?:\\s*;\\s*charset=(?:utf-8|\"utf-8\"))?\\s*")) throw new Failure(Code.UNSUPPORTED_MEDIA_TYPE);
        if(request.getContentLengthLong()>BODY_CAP) throw new Failure(Code.PAYLOAD_TOO_LARGE);
        try {
            byte[] body=request.getInputStream().readNBytes(BODY_CAP+1);if(body.length>BODY_CAP) throw new Failure(Code.PAYLOAD_TOO_LARGE);
            JsonNode root=decode(body,BODY_CAP); exact(root,fields);
            if(!integral(root.get("schemaVersion"),1,1)) throw new Failure(Code.INVALID_REQUEST);
            return root;
        } catch(Failure f) { throw f; } catch(IOException|RuntimeException e) { throw new Failure(Code.INVALID_REQUEST); }
    }
    public JsonNode decode(byte[] bytes,int cap) {
        if(cap<0||cap>BODY_CAP) throw new IllegalArgumentException("invalid codec byte cap");
        if(bytes.length>cap) throw new Failure(Code.PAYLOAD_TOO_LARGE);
        return parse(utf8(bytes));
    }
    private JsonNode parse(String text) {
        try(var p=mapper.createParser(text)) {
            var root=mapper.readTree(p);if(root==null||p.nextToken()!=null) throw new Failure(Code.INVALID_REQUEST);
            scalarTree(root);return root;
        } catch(Failure f) { throw f; } catch(RuntimeException e) { throw new Failure(Code.INVALID_REQUEST); }
    }
    private void scalarTree(JsonNode node) {
        if(node.isTextual()) AnnouncementValues.scalar(node.asText());
        if(node.isNumber()&&!Double.isFinite(node.asDouble())) throw new Failure(Code.INVALID_REQUEST);
        if(node.isObject()) for(String name:node.propertyNames()) { AnnouncementValues.scalar(name);scalarTree(node.get(name)); }
        else if(node.isArray()) for(var child:node) scalarTree(child);
    }
    private static boolean integral(JsonNode n,long min,long max) { return n!=null&&n.isNumber()&&n.decimalValue().stripTrailingZeros().scale()<=0&&n.decimalValue().compareTo(java.math.BigDecimal.valueOf(min))>=0&&n.decimalValue().compareTo(java.math.BigDecimal.valueOf(max))<=0; }
    private static String utf8(byte[] bytes) {
        try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch(java.nio.charset.CharacterCodingException e) { throw new Failure(Code.INVALID_REQUEST); }
    }
    public void exact(JsonNode node,Set<String> fields) { if(node==null||!node.isObject()||!Set.copyOf(node.propertyNames()).equals(fields)) throw new Failure(Code.INVALID_REQUEST); }
    public String text(JsonNode node,String field,Field error) { if(node.get(field)==null||!node.get(field).isTextual()) throw new Failure(Code.INVALID_REQUEST,error);return node.get(field).asText(); }
    public <E extends Enum<E>> E enumeration(Class<E> type,String value,Field error) { try { return Enum.valueOf(type,value); } catch(RuntimeException e) { throw new Failure(Code.INVALID_REQUEST,error); } }
    public Key key(HttpServletRequest request) { var keys=Collections.list(request.getHeaders("Idempotency-Key"));if(keys.size()!=1) throw new Failure(Code.INVALID_IDEMPOTENCY_KEY,Field.IDEMPOTENCY_KEY);return new Key(keys.getFirst()); }
    public Write write(JsonNode n,boolean create) {
        if(!n.get("pinned").isBoolean()) throw new Failure(Code.INVALID_REQUEST);
        Status status=enumeration(Status.class,text(n,"status",null),null);
        if(create&&status!=Status.DRAFT) throw new Failure(Code.INVALID_REQUEST);
        return new Write(enumeration(Category.class,text(n,"category",Field.CATEGORY),Field.CATEGORY),text(n,"title",Field.TITLE),text(n,"body",Field.BODY),n.get("pinned").booleanValue(),status);
    }
    public Update update(JsonNode n) { if(!integral(n.get("expectedRevision"),1,9007199254740991L)) throw new Failure(Code.INVALID_REQUEST,Field.EXPECTED_REVISION);return new Update(write(n,false),n.get("expectedRevision").longValue()); }
    public Query query(Map<String,String> params,boolean operator) {
        int size=20;String rawSize=params.get("pageSize");
        if(rawSize!=null) { if(!rawSize.matches("[1-9][0-9]?")) throw new Failure(Code.INVALID_REQUEST,Field.PAGE_SIZE);size=Integer.parseInt(rawSize); }
        Status status=params.containsKey("status")?enumeration(Status.class,params.get("status"),null):null;
        Anchor anchor=null;String cursor=params.get("cursor");
        if(cursor!=null) {
            try {
                var n=cursor(cursor,operator?"operator-announcements":"announcements",operator?object("status",status==null?null:status.name()):Map.of());var point=n.get("anchor");
                String at=operator?"updatedAt":"publishedAt";exact(point,operator?Set.of("updatedAt","id"):Set.of("pinned","publishedAt","id"));
                if(!operator&&!point.get("pinned").isBoolean()) throw new Failure(Code.INVALID_CURSOR,Field.CURSOR);
                anchor=new Anchor(operator?null:point.get("pinned").booleanValue(),instant(text(point,at,Field.CURSOR)),AnnouncementValues.id(text(point,"id",Field.CURSOR)));
            } catch(RuntimeException e) { throw new Failure(Code.INVALID_CURSOR,Field.CURSOR); }
        }
        return new Query(size,anchor,status);
    }
    private JsonNode cursor(String value,String kind,Map<String,Object> filters) {
        if(value.length()>1024||!value.matches("[A-Za-z0-9_-]+")) throw new Failure(Code.INVALID_CURSOR,Field.CURSOR);
        byte[] bytes=Base64.getUrlDecoder().decode(value);if(!Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(value)) throw new Failure(Code.INVALID_CURSOR,Field.CURSOR);
        var n=decode(bytes,1024);exact(n,Set.of("v","kind","filters","anchor"));
        if(!integral(n.get("v"),1,1)||!n.get("kind").isTextual()||!n.get("kind").asText().equals(kind)||!n.get("filters").equals(mapper.valueToTree(filters))) throw new Failure(Code.INVALID_CURSOR,Field.CURSOR);
        return n;
    }
    public String next(Query q,Summary last) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(object("v",1,"kind","announcements","filters",Map.of(),"anchor",object("pinned",last.pinned(),"publishedAt",time(last.publishedAt()),"id",last.id().toString()))));
    }
    public String next(Query q,OperatorAnnouncement last) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(object("v",1,"kind","operator-announcements","filters",object("status",q.status()==null?null:q.status().name()),"anchor",object("updatedAt",time(last.updatedAt()),"id",last.id().toString()))));
    }
    public Map<String,Object> summary(Summary r) { return object("id",r.id().toString(),"category",r.category().name(),"title",r.title(),"pinned",r.pinned(),"publishedAt",time(r.publishedAt()),"updatedAt",time(r.updatedAt())); }
    public Map<String,Object> operator(OperatorAnnouncement r) { return object("id",r.id().toString(),"category",r.category().name(),"title",r.title(),"body",r.body(),"pinned",r.pinned(),"status",r.status().name(),"revision",r.revision(),"publishedAt",time(r.publishedAt()),"createdAt",time(r.createdAt()),"updatedAt",time(r.updatedAt())); }
    public ResponseEntity<byte[]> response(int status,Map<String,Object> values) {
        var result=object("schemaVersion",1);result.putAll(values);byte[] data=bytes(result);if(data.length>RESPONSE_CAP) throw new Failure(Code.TEMPORARILY_UNAVAILABLE);
        return HttpOutcomeResponse.of(ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).header("Cache-Control","no-store").header("Referrer-Policy","no-referrer").body(data), HttpOutcome.Result.GOOD);
    }
    public ResponseEntity<byte[]> failure(Failure f) {
        int status=switch(f.code()) {
            case OPERATOR_FORBIDDEN->403;case NOT_FOUND->404;case IDEMPOTENCY_CONFLICT,REVISION_CONFLICT->409;
            case IDEMPOTENCY_EXPIRED->410;case PAYLOAD_TOO_LARGE->413;case UNSUPPORTED_MEDIA_TYPE->415;
            case FEATURE_UNAVAILABLE,WRITE_DISABLED,TEMPORARILY_UNAVAILABLE->503;default->400;
        };
        var builder=ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).header("Cache-Control","no-store").header("Referrer-Policy","no-referrer");
        return HttpOutcomeResponse.of(builder.body(bytes(object("schemaVersion",1,"code",f.code().name(),"field",f.field()==null?null:f.field().wire()))), switch (f.code()) {
            case FEATURE_UNAVAILABLE, WRITE_DISABLED, TEMPORARILY_UNAVAILABLE -> HttpOutcome.Result.BAD;
            default -> HttpOutcome.Result.EXCLUDED;
        });
    }
    public static LinkedHashMap<String,Object> object(Object... pairs) { var m=new LinkedHashMap<String,Object>();for(int i=0;i<pairs.length;i+=2) m.put((String)pairs[i],pairs[i+1]);return m; }
    public byte[] bytes(Object value) { return mapper.writeValueAsBytes(value); }
    public static String time(Instant value) { return value==null?null:TIME.format(value); }
    private static String id(UUID value) { return value==null?null:value.toString(); }
    private static Instant instant(String value) { if(!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z")) throw new IllegalArgumentException();var at=Instant.parse(value);if(!time(at).equals(value)) throw new IllegalArgumentException();return at; }
}
