package com.pinpop.placeimage.infrastructure.codec;

import com.pinpop.placeimage.domain.ImageLimits;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class SafeImageFetchTest {
    @ParameterizedTest @ValueSource(strings={"http://example.org/a", "https://user:pass@example.org/a", "https://127.0.0.1/a",
        "https://169.254.169.254/a", "https://[::1]/a", "https://[fd00::1]/a", "https://[::ffff:127.0.0.1]/a",
        "https://[2002:7f00:1::]/a", "https://[2001:db8::1]/a", "https://100.64.0.1/a", "https://192.168.1.1/a"})
    void rejectsNonPublicTargets(String url) {
        assertThatThrownBy(() -> PublicImageTarget.validate(URI.create(url))).isInstanceOf(java.io.IOException.class)
            .hasMessageNotContaining(url);
    }
    @Test void actualLoopbackBodyAndRedirectLimitsAndMimeAreEnforcedWithoutCredentialForwarding() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var calls=new AtomicInteger();
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isNull();
            assertThat(exchange.getRequestHeaders().getFirst("Cookie")).isNull();
            assertThat(exchange.getRequestHeaders().getFirst("Referer")).isNull();
            String path=exchange.getRequestURI().getPath();
            if(path.startsWith("/redirect")) {
                int n=Integer.parseInt(path.substring(9));
                exchange.getResponseHeaders().set("Location",n==1 ? "/image" : "/redirect"+(n-1));
                exchange.getResponseHeaders().set("Set-Cookie","secret=ignored");
                exchange.sendResponseHeaders(302,-1);
            } else {
                exchange.getResponseHeaders().set("Content-Type",path.equals("/wrong") ? "text/html" : "image/png");
                byte[] data=new byte[path.equals("/big") ? ImageLimits.INPUT_BYTES+1 : 25];
                exchange.sendResponseHeaders(200,data.length);
                try { exchange.getResponseBody().write(data); } catch(java.io.IOException cancelled) { }
            }
            exchange.close();
        });server.start();
        try {
            String origin="http://fixture.invalid:"+server.getAddress().getPort();
            var dns=new DnsResolver() {
                public InetAddress[] resolve(String host) throws UnknownHostException { return new InetAddress[]{InetAddress.getByName("127.0.0.1")}; }
                public String resolveCanonicalHostname(String host) { return host; }
            };
            var fetch=new SafeImageFetch(uri -> { if(!uri.getHost().equals("fixture.invalid")) throw new java.io.IOException(); },dns);
            assertThat(fetch.fetch(URI.create(origin+"/redirect3"))).hasSize(25);assertThat(calls.get()).isEqualTo(4);
            calls.set(0);
            assertThatThrownBy(() -> fetch.fetch(URI.create(origin+"/redirect4"))).isInstanceOf(java.io.IOException.class);assertThat(calls.get()).isEqualTo(4);
            assertThatThrownBy(() -> fetch.fetch(URI.create(origin+"/wrong"))).isInstanceOf(java.io.IOException.class);
            assertThatThrownBy(() -> fetch.fetch(URI.create(origin+"/big"))).isInstanceOf(java.io.IOException.class);
        } finally { server.stop(0); }
    }
    @Test void reliableFetchRetainsClosedStatusAndBoundedRetryAfterWithoutHiddenRetries()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var calls=new AtomicInteger();
        server.createContext("/",e->{calls.incrementAndGet();e.getResponseHeaders().set("Retry-After","999999");e.sendResponseHeaders(Integer.parseInt(e.getRequestURI().getPath().substring(1)),-1);e.close();});server.start();
        try{
            var fetch=new SafeImageFetch(uri->{},new DnsResolver(){public InetAddress[] resolve(String host)throws UnknownHostException{return new InetAddress[]{InetAddress.getLoopbackAddress()};}public String resolveCanonicalHostname(String host){return host;}});
            for(var entry:Map.of(401,"ACCESS_DENIED",403,"ACCESS_DENIED",429,"RATE_LIMITED",502,"UNAVAILABLE",503,"UNAVAILABLE",504,"UNAVAILABLE",404,"HTTP_4XX",500,"HTTP_5XX").entrySet()){
                int before=calls.get();
                assertThatThrownBy(()->fetch.fetch(URI.create("http://fixture.invalid:"+server.getAddress().getPort()+"/"+entry.getKey()),true))
                    .isInstanceOf(com.pinpop.placeimage.application.port.out.ImageFailure.class).hasMessage(entry.getValue()).hasNoCause()
                    .satisfies(error->{if(entry.getKey()==429)assertThat(((com.pinpop.placeimage.application.port.out.ImageFailure)error).retryAfterSeconds()).isEqualTo(60);});
                assertThat(calls.get()-before).isOne();
            }
        }finally{server.stop(0);}
    }
    @Test void privateRedirectIsValidatedBeforeNextConnection() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var calls=new AtomicInteger();
        server.createContext("/",e -> {calls.incrementAndGet();e.getResponseHeaders().set("Location","https://169.254.169.254/latest/meta-data");e.sendResponseHeaders(302,-1);e.close();});server.start();
        try {
            var fetch=new SafeImageFetch(uri -> {if(!uri.getHost().equals("fixture.invalid")) PublicImageTarget.validate(uri);},new DnsResolver(){
                public InetAddress[] resolve(String h) throws UnknownHostException{return new InetAddress[]{InetAddress.getByName("127.0.0.1")};}
                public String resolveCanonicalHostname(String h){return h;}
            });
            assertThatThrownBy(() -> fetch.fetch(URI.create("http://fixture.invalid:"+server.getAddress().getPort()+"/"))).isInstanceOf(java.io.IOException.class);
            assertThat(calls.get()).isEqualTo(1);
        } finally {server.stop(0);}
    }
}
