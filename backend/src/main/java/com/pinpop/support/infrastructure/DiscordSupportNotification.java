package com.pinpop.support.infrastructure;

import com.pinpop.support.application.port.out.SupportNotificationPort;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The only production destination is Discord API v10; no target URL is accepted from configuration. */
public final class DiscordSupportNotification implements SupportNotificationPort, AutoCloseable {
    private static final int CAP = 64 * 1024;
    private static final int DESCRIPTION_LIMIT = 3500;
    private static final String TRUNCATED = "\n\n이하 생략 · 전체 내용은 관리자 페이지에서 확인해 주세요.";
    private static final BigDecimal FALLBACK = BigDecimal.valueOf(60);
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16).maxStringLength(CAP).maxNumberLength(128).build()).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private final URI target;
    private final String opsLink;
    private final CloseableHttpClient client;
    private final ExecutorService calls = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("support-notification-",0).factory());

    public DiscordSupportNotification(String id, String token, String opsOrigin) {
        this(productionTarget(id, token), opsOrigin, false);
    }
    /** Package-private direct test wiring only. There is no environment/property switch to this binding. */
    DiscordSupportNotification(URI loopback, String opsOrigin) { this(loopback, opsOrigin, true); }
    private DiscordSupportNotification(URI target, String opsOrigin, boolean test) {
        if (test && (!"http".equals(target.getScheme()) || !"127.0.0.1".equals(target.getHost()) || target.getPort()<1
                || target.getPort()>65535 || target.getRawUserInfo()!=null || target.getRawFragment()!=null
                || !"wait=true".equals(target.getRawQuery()) || !target.getRawPath().matches("/api/v10/webhooks/[1-9][0-9]{0,19}/[A-Za-z0-9_-]{1,256}")))
            throw invalidConfig();
        this.target=target;this.opsLink=opsOrigin(opsOrigin)+"/ops/support";
        var connections=PoolingHttpClientConnectionManagerBuilder.create().setMaxConnTotal(1).setMaxConnPerRoute(1)
            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(2)).setSocketTimeout(Timeout.ofSeconds(5)).build()).build();
        client=HttpClients.custom().setConnectionManager(connections).disableRedirectHandling().disableAutomaticRetries()
            .disableCookieManagement().disableAuthCaching().disableContentCompression().disableConnectionState()
            .setDefaultRequestConfig(RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofSeconds(2)).setResponseTimeout(Timeout.ofSeconds(5)).build())
            .setUserAgent("PinPop-Support/1").build();
    }
    private static URI productionTarget(String id,String token) {
        if(id==null||!id.matches("[1-9][0-9]{0,19}")||token==null||!token.matches("[A-Za-z0-9_-]{1,256}")) throw invalidConfig();
        return URI.create("https://discord.com/api/v10/webhooks/"+id+"/"+token+"?wait=true");
    }
    private static String opsOrigin(String value) {
        try {
            URI origin=URI.create(value);
            if(!"https".equals(origin.getScheme())||origin.getHost()==null||origin.getRawUserInfo()!=null||origin.getRawQuery()!=null
                    ||origin.getRawFragment()!=null||value.length()>300||!origin.getRawPath().isEmpty()||origin.getPort()==0||origin.getPort()>65535) throw invalidConfig();
            return origin.toASCIIString();
        } catch(RuntimeException invalid) { throw invalidConfig(); }
    }
    private static IllegalArgumentException invalidConfig() { return new IllegalArgumentException("invalid support delivery configuration"); }
    @Override public Result send(Metadata metadata) {
        byte[] body=payload(metadata);
        var request=new HttpPost(target);request.setEntity(new ByteArrayEntity(body,ContentType.APPLICATION_JSON));
        request.setHeader("Accept","application/json");
        var observed429=new AtomicReference<BigDecimal>();
        Future<Result> future;
        try { future=calls.submit(()->execute(request,observed429)); }
        catch(RejectedExecutionException stopped) { return Result.failed(Failure.NETWORK); }
        try { return future.get(5,TimeUnit.SECONDS); }
        catch(TimeoutException timeout) { request.cancel();future.cancel(true);return observed429.get()==null?Result.failed(Failure.TIMEOUT):Result.limited(observed429.get()); }
        catch(InterruptedException interrupted) { request.cancel();future.cancel(true);Thread.currentThread().interrupt();return Result.failed(Failure.NETWORK); }
        catch(ExecutionException sanitized) { return observed429.get()==null?Result.failed(Failure.NETWORK):Result.limited(observed429.get()); }
    }
    @SuppressWarnings("deprecation")
    private Result execute(HttpPost request,AtomicReference<BigDecimal> observed429) {
        CloseableHttpResponse response=null;
        try {
            response=client.execute(request);int status=response.getCode();
            if(status==429) {
                var values=response.getHeaders("Retry-After");BigDecimal header=null;
                for(var value:values) header=max(header,seconds(value.getValue()));
                observed429.set(header==null?FALLBACK:header);
                BigDecimal body=null;
                try { var node=json(response);if(node!=null&&node.isObject()&&node.get("retry_after")!=null&&node.get("retry_after").isNumber()) body=seconds(node.get("retry_after").asString()); }
                catch(RuntimeException | java.io.IOException invalidBody) { /* Header or conservative fallback still governs the whole destination. */ }
                BigDecimal wait=max(header,body);return Result.limited(wait==null?FALLBACK:wait);
            }
            if(status>=300&&status<=499) return Result.failed(Failure.PROVIDER_REJECTED);
            if(status>=500&&status<=599) return Result.failed(Failure.PROVIDER_5XX);
            if(status!=200) return Result.failed(Failure.INVALID_RESPONSE);
            JsonNode node=json(response);
            return node!=null&&node.isObject()&&node.get("id")!=null&&node.get("id").isString()
                &&node.get("id").asString().matches("[1-9][0-9]{0,19}")?Result.sent(node.get("id").asString()):Result.failed(Failure.INVALID_RESPONSE);
        } catch(java.net.SocketTimeoutException timeout) { return observed429.get()==null?Result.failed(Failure.TIMEOUT):Result.limited(observed429.get()); }
        catch(Exception sanitized) { return observed429.get()==null?Result.failed(response==null?Failure.NETWORK:Failure.INVALID_RESPONSE):Result.limited(observed429.get()); }
        finally { if(response!=null) response.close(CloseMode.IMMEDIATE); }
    }
    private static JsonNode json(CloseableHttpResponse response) throws java.io.IOException {
        var content=response.getFirstHeader("Content-Type");
        if(content==null||!content.getValue().trim().matches("(?i)application/json(?:\\s*;\\s*charset=(?:utf-8|\"utf-8\"))?")) return null;
        if(response.getFirstHeader("Content-Encoding")!=null) return null;
        var entity=response.getEntity();if(entity==null||entity.getContentLength()>CAP) return null;
        var output=new ByteArrayOutputStream();
        var stream=entity.getContent();
        {
            byte[] buffer=new byte[4096];int count;
            while((count=stream.read(buffer))!=-1) { if(output.size()+count>CAP) return null;output.write(buffer,0,count); }
        }
        String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(output.toByteArray())).toString();
        return JSON.readTree(text);
    }
    private byte[] payload(Metadata m) {
        String content="새 문의 접수\n접수 번호: "+m.number()+"\n유형: "+m.category()+"\n플랫폼: "+(m.platform()==null?"미포함":m.platform())
            +"\n앱 버전: "+(m.appVersion()==null?"미포함":m.appVersion())+"\n빌드 버전: "+(m.buildVersion()==null?"미포함":m.buildVersion())
            +"\n접수 시각: "+DateTimeFormatter.ISO_INSTANT.format(m.receivedAt())+"\n운영함: "+opsLink;
        if(content.codePointCount(0,content.length())>1500) throw invalidConfig();
        var embed=Map.of("title",m.title(),"description",description(m.body()),"url",opsLink);
        return JSON.writeValueAsBytes(Map.of("content",content,"embeds",java.util.List.of(embed),"allowed_mentions",Map.of("parse",java.util.List.of()),"tts",false));
    }
    private static String description(String body) {
        if(body.length()<=DESCRIPTION_LIMIT) return body;
        int end=DESCRIPTION_LIMIT-TRUNCATED.length();
        if(Character.isHighSurrogate(body.charAt(end-1))) end--;
        return body.substring(0,end)+TRUNCATED;
    }
    private static BigDecimal seconds(String value) {
        if(value==null||value.length()>128||!value.trim().matches("[+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]{1,6})?")) return null;
        try { var number=new BigDecimal(value.trim());return number.signum()>=0?number:null; } catch(NumberFormatException invalid) { return null; }
    }
    private static BigDecimal max(BigDecimal a,BigDecimal b) { return a==null?b:b==null?a:a.max(b); }
    @Override public void close() { calls.shutdownNow();try { client.close(CloseMode.IMMEDIATE); } catch(RuntimeException ignored) { /* No provider diagnostics escape. */ } }
}
