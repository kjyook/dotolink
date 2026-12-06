package com.pinpop.extractionjob.worker.push;

import com.pinpop.extractionjob.application.port.out.ExtractionPushGateway;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicInteger;

/** Uses the production APNs serializer/response parser with a generated test key and loopback only. */
public final class AutoSaveLoopbackPushFixture implements AutoCloseable {
    public String body;public final AtomicInteger sends=new AtomicInteger();public int response=200;
    private final HttpServer server;private final ApnsHttp2Transport transport;
    public AutoSaveLoopbackPushFixture()throws Exception{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/fixture",e->{body=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);sends.incrementAndGet();
            e.sendResponseHeaders(response,-1);e.close();});server.start();
        var keys=KeyPairGenerator.getInstance("EC");keys.initialize(new ECGenParameterSpec("secp256r1"));
        transport=new ApnsHttp2Transport("ABCDEFGHIJ","0123456789",keys.generateKeyPair().getPrivate(),Clock.systemUTC(),HttpClient.newHttpClient());
    }
    public ExtractionPushGateway gateway(){return r->{
        var actual=transport.httpRequest(new ApnsTransport.Request(r.deviceToken(),r.environment(),r.bundleId(),r.deliveryId(),r.collapseId(),r.eventType(),r.resumeId(),r.expiresAt(),r.existingOnly()));
        var result=transport.exchange(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/fixture")).POST(actual.bodyPublisher().orElseThrow()).build());
        return new ExtractionPushGateway.Response(result.status(),result.reason(),result.retryAfter());
    };}
    public void close(){server.stop(0);}
}
