package com.pinpop.placeresolution.infrastructure.bookmarkimport;

import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkAcquisition.*;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.GZIPOutputStream;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;

class BookmarkHttpTransportTest {
    ExecutorService executor;HttpServer server;URI uri;
    @BeforeEach void start()throws Exception{executor=Executors.newFixedThreadPool(2);server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);uri=URI.create("http://localhost:"+server.getAddress().getPort()+"/fixture");}
    @AfterEach void stop(){server.stop(0);executor.shutdownNow();}
    BookmarkHttpTransport loopback(){return new BookmarkHttpTransport(executor,new DnsResolver(){public InetAddress[] resolve(String host)throws UnknownHostException{return new InetAddress[]{InetAddress.getByName("127.0.0.1")};}public String resolveCanonicalHostname(String h){return h;}});}
    @Test void realStreamHasNoCredentialsCookiesOrAutomaticRedirectFollow()throws Exception{
        var calls=new AtomicInteger();server.createContext("/fixture",e->{calls.incrementAndGet();assertThat(e.getRequestHeaders()).doesNotContainKeys("Authorization","Cookie");e.getResponseHeaders().set("Set-Cookie","private=ignored");e.getResponseHeaders().set("Location","http://127.0.0.1:1/never");e.sendResponseHeaders(302,-1);e.close();});server.start();
        var response=loopback().get(uri,1024,deadline(),()->{});assertThat(response.status()).isEqualTo(302);assertThat(response.body()).isEmpty();assertThat(calls).hasValue(1);
    }
    @Test void gzipDecodedBytesAreBoundedIndependentlyOfCompressedWire()throws Exception{
        var output=new ByteArrayOutputStream();try(var gzip=new GZIPOutputStream(output)){gzip.write("A".repeat(4096).getBytes());}byte[] compressed=output.toByteArray();
        server.createContext("/fixture",e->{e.getResponseHeaders().set("Content-Type","application/json");e.getResponseHeaders().set("Content-Encoding","gzip");e.sendResponseHeaders(200,compressed.length);e.getResponseBody().write(compressed);e.close();});server.start();
        assertThatThrownBy(()->loopback().get(uri,512,deadline(),()->{})).isInstanceOfSatisfying(Failed.class,e->assertThat(e.kind()).isEqualTo(FailureKind.TOO_LARGE));
    }
    @Test void chunkedOversizeAndHtmlAreNeverAcceptedAsPartialJson()throws Exception{
        var html=new AtomicBoolean();server.createContext("/fixture",e->{e.getResponseHeaders().set("Content-Type",html.get()?"text/html":"application/json");e.sendResponseHeaders(200,0);try{e.getResponseBody().write("X".repeat(1025).getBytes());}finally{e.close();}});server.start();
        assertThatThrownBy(()->loopback().get(uri,1024,deadline(),()->{})).isInstanceOfSatisfying(Failed.class,e->assertThat(e.kind()).isEqualTo(FailureKind.TOO_LARGE));html.set(true);
        assertThatThrownBy(()->loopback().get(uri,1024,deadline(),()->{})).isInstanceOfSatisfying(Failed.class,e->assertThat(e.kind()).isEqualTo(FailureKind.ACCESS_DENIED));
    }
    @Test void retryAfterAndUnavailableResponsesAreBoundedWithoutReadingErrorPayloads()throws Exception{
        server.createContext("/fixture",e->{e.getResponseHeaders().set("Retry-After","9999999999");e.sendResponseHeaders(429,0);e.close();});server.start();var reply=loopback().get(uri,1024,deadline(),()->{});
        assertThat(reply.status()).isEqualTo(429);assertThat(reply.retryAfter()).isEqualTo(86400);assertThat(reply.body()).isEmpty();
    }
    @Test void productionDnsRejectsPrivateAddressesBeforeConnecting()throws Exception{
        var requests=new AtomicInteger();server.createContext("/fixture",e->{requests.incrementAndGet();e.close();});server.start();
        assertThatThrownBy(()->new BookmarkHttpTransport(executor).get(uri,1024,deadline(),()->{})).isInstanceOfSatisfying(Failed.class,e->assertThat(e.kind()).isEqualTo(FailureKind.ACCESS_DENIED));assertThat(requests).hasValue(0);
        for(String address:List.of("0.0.0.0","127.0.0.1","10.0.0.1","169.254.169.254","172.16.0.1","192.168.1.1","100.64.0.1","192.0.2.1","198.18.0.1","203.0.113.1","::1","fc00::1","fe80::1","2001:db8::1","2002::1"))assertThat(BookmarkHttpTransport.publicAddress(InetAddress.getByName(address))).as(address).isFalse();
        assertThat(BookmarkHttpTransport.publicAddress(InetAddress.getByName("8.8.8.8"))).isTrue();
    }
    @Test void cancelledUninterruptibleDnsRetainsBothPhysicalSlotsUntilItActuallyExits()throws Exception{
        var dnsEntered=new CountDownLatch(2);var release=new CountDownLatch(1);var calls=new AtomicInteger();
        var transport=new BookmarkHttpTransport(executor,new DnsResolver(){
            public InetAddress[] resolve(String host)throws UnknownHostException{calls.incrementAndGet();dnsEntered.countDown();while(release.getCount()>0)try{release.await(100,TimeUnit.MILLISECONDS);}catch(InterruptedException ignored){}throw new UnknownHostException("synthetic DNS unavailable");}
            public String resolveCanonicalHostname(String h){return h;}
        });
        try(var clients=Executors.newFixedThreadPool(2)){
            var futures=new ArrayList<Future<?>>();for(int n=0;n<2;n++)futures.add(clients.submit(()->assertThatThrownBy(()->transport.get(uri,1024,System.nanoTime()+500_000_000L,()->{})).isInstanceOf(Failed.class)));
            try{assertThat(dnsEntered.await(2,TimeUnit.SECONDS)).isTrue();for(var f:futures)f.get(2,TimeUnit.SECONDS);
                assertThatThrownBy(()->transport.get(uri,1024,deadline(),()->{})).isInstanceOf(Failed.class);assertThat(calls).hasValue(2);
            }finally{release.countDown();}
        }
    }
    static long deadline(){return System.nanoTime()+5_000_000_000L;}
}
