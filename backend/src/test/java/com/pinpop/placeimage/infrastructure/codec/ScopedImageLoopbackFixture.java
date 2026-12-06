package com.pinpop.placeimage.infrastructure.codec;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.*;
import java.util.jar.*;
import org.apache.hc.client5.http.DnsResolver;

/** Runs the packaged codec over a loopback-only HTTP test transport. */
public final class ScopedImageLoopbackFixture {
    private ScopedImageLoopbackFixture() {}

    public static void install(ProcessImageCodec codec) throws Exception {
        var field = ProcessImageCodec.class.getDeclaredField("jar");
        field.setAccessible(true);
        Path jar = (Path) field.get(codec);
        Path fixture = jar.resolveSibling("loopback-fixture.jar");
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Main-Class", ScopedImageLoopbackMain.class.getName());
        String classFile = ScopedImageLoopbackMain.class.getName().replace('.', '/');
        try (var input = new JarFile(jar.toFile()); var output = new JarOutputStream(Files.newOutputStream(fixture), manifest)) {
            for (var entries = input.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                if (entry.getName().equals("META-INF/MANIFEST.MF")) continue;
                output.putNextEntry(new JarEntry(entry.getName()));
                try (var bytes = input.getInputStream(entry)) { bytes.transferTo(output); }
                output.closeEntry();
            }
            for (String name : new String[]{classFile + ".class", classFile + "$1.class"}) {
                output.putNextEntry(new JarEntry(name));
                try (var bytes = ScopedImageLoopbackFixture.class.getResourceAsStream("/" + name)) { bytes.transferTo(output); }
                output.closeEntry();
            }
        }
        Files.move(fixture, jar, StandardCopyOption.REPLACE_EXISTING);
    }
}

/** Test-jar entrypoint only. The shipping child retains its HTTPS and public DNS checks. */
final class ScopedImageLoopbackMain {
    public static void main(String[] args) {
        var fetch = new SafeImageFetch(uri -> {
            if (!"first.invalid".equals(uri.getHost()) && !"second.invalid".equals(uri.getHost()) && !"images.example.org".equals(uri.getHost())) throw new IOException();
        }, new DnsResolver() {
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
            }
            public String resolveCanonicalHostname(String host) { return host; }
        });
        ImageCodecProcess.run(args, request -> fetch.fetchScoped(
            URI.create("http:" + request.uri().toASCIIString().substring("https:".length())), request.hostWaits()));
    }
}
