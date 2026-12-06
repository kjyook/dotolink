package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import com.pinpop.opsobservability.application.service.RuntimeTelemetryService;
import com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class RuntimeTelemetryTlsTest {
    @TempDir Path directory;
    @Test void exporterTrustIsPrivateAndHostnameValidationRemainsEnabled() throws Exception {
        Path store = directory.resolve("receiver.p12");
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","keytool").toString(),
            "-genkeypair","-alias","receiver","-keyalg","RSA","-keysize","2048","-validity","2",
            "-dname","CN=fixture","-ext","SAN=IP:127.0.0.1","-keystore",store.toString(),
            "-storetype","PKCS12","-storepass","fixture-password","-keypass","fixture-password","-noprompt").redirectErrorStream(true).start();
        process.getInputStream().readAllBytes();
        assertThat(process.waitFor()).isZero();
        var keys = java.security.KeyStore.getInstance("PKCS12");
        try (var input=Files.newInputStream(store)) { keys.load(input,"fixture-password".toCharArray()); }
        var km = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys,"fixture-password".toCharArray());
        var tls = SSLContext.getInstance("TLS"); tls.init(km.getKeyManagers(),null,null);
        byte[] pem = ("-----BEGIN CERTIFICATE-----\n"+java.util.Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(keys.getCertificate("receiver").getEncoded())+"\n-----END CERTIFICATE-----\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        var receiver = com.sun.net.httpserver.HttpsServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        receiver.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(tls));
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        receiver.createContext("/", e -> { e.getRequestBody().readAllBytes(); calls.incrementAndGet(); e.getResponseHeaders().set("Content-Type","application/x-protobuf"); e.sendResponseHeaders(200,-1); e.close(); });
        receiver.start();
        var global = SSLContext.getDefault();
        String globalStore = System.getProperty("javax.net.ssl.trustStore");
        try {
            for (String mode : new String[]{"trusted","wrong-san","untrusted"}) {
                int before = calls.get();
                String host = mode.equals("wrong-san") ? "localhost" : "127.0.0.1";
                try (var sink = new OtelRuntimeSignalSink("pinpop-api","fixture","prod",1,"https://"+host+":"+receiver.getAddress().getPort(),"",
                        mode.equals("untrusted") ? null : pem,true)) {
                    var t = new RuntimeTelemetryService(sink,false);
                    t.begin(RuntimeTelemetry.Operation.HTTP_REQUEST,null,null,true).finish("good");
                    sink.flush();
                }
                assertThat(calls.get()-before).as(mode).isEqualTo(mode.equals("trusted") ? 2 : 0);
            }
            assertThat(SSLContext.getDefault()).isSameAs(global);
            assertThat(System.getProperty("javax.net.ssl.trustStore")).isEqualTo(globalStore);
        } finally { receiver.stop(0); }
    }

    @Test void rejectedReceiverDoesNotRetryOrLogItsBody(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var receiver = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        receiver.createContext("/", e -> {
            e.getRequestBody().readAllBytes(); calls.incrementAndGet();
            byte[] body=RuntimeTelemetryTest.SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            e.sendResponseHeaders(503,body.length); e.getResponseBody().write(body); e.close();
        });
        receiver.start();
        try (var sink = new OtelRuntimeSignalSink("pinpop-api","fixture","dev",1,"http://127.0.0.1:"+receiver.getAddress().getPort(),"",null,true)) {
            var t = new RuntimeTelemetryService(sink,false);
            t.begin(RuntimeTelemetry.Operation.HTTP_REQUEST,null,null,true).finish("good");
            sink.flush();
            assertThat(calls.get()).isEqualTo(2); // One trace POST and one log POST, no SDK retry.
            assertThat(output).doesNotContain(RuntimeTelemetryTest.SECRET);
        } finally { receiver.stop(0); }
    }
}
