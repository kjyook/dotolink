package com.pinpop.placeenrichment.live;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.Certificate;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** Test-only one HTTPS origin. TLS trust is local to its clients; no OS/user trust or app data. */
final class LiveHttpsOrigin implements AutoCloseable {
    private final HttpsServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpClient upstream = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private final SSLContext clientTls;
    private volatile URI backend;
    private volatile byte[] bootstrap = new byte[0];
    private final Map<String, Path> objects = new ConcurrentHashMap<>();
    private final Map<String, Integer> objectGets = new ConcurrentHashMap<>();
    private final Map<String, byte[]> preview = new ConcurrentHashMap<>();
    private static final Set<String> HOP = Set.of("connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade", "host", "content-length", "expect");
    LiveHttpsOrigin() throws Exception {
        char[] password = UUID.randomUUID().toString().toCharArray();
        Path directory = Files.createTempDirectory("pinpop-live-tls-"+ProcessHandle.current().pid()+"-"); Path file = directory.resolve("localhost.p12");
        KeyStore keys = KeyStore.getInstance("PKCS12"); Certificate certificate;
        try {
            var command = List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair", "-alias", "localhost",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-keyalg", "RSA", "-keysize", "2048", "-validity", "1",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", new String(password), "-keypass", new String(password), "-noprompt");
            Process child = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try { if (!child.waitFor(15, TimeUnit.SECONDS) || child.exitValue() != 0) throw new IOException("temporary TLS setup unavailable"); }
            finally { if (child.isAlive()) child.destroyForcibly(); }
            try (var input = Files.newInputStream(file)) { keys.load(input, password); }
            certificate = keys.getCertificate("localhost");
        } finally { Files.deleteIfExists(file); Files.deleteIfExists(directory); }
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); km.init(keys, password); Arrays.fill(password, '\0');
        var tls = SSLContext.getInstance("TLS"); tls.init(km.getKeyManagers(), null, new SecureRandom());
        var trust = KeyStore.getInstance(KeyStore.getDefaultType()); trust.load(null, null); trust.setCertificateEntry("localhost", certificate);
        var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); tm.init(trust);
        clientTls = SSLContext.getInstance("TLS"); clientTls.init(null, tm.getTrustManagers(), new SecureRandom());
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0); server.setHttpsConfigurator(new HttpsConfigurator(tls)); server.setExecutor(executor);
        server.createContext("/api/", this::proxy);
        server.createContext("/bootstrap", exchange -> {
            String origin = exchange.getRequestHeaders().getFirst("Origin"), site = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
            if (!exchange.getRequestMethod().equals("GET") || !exchange.getRequestURI().getRawPath().equals("/bootstrap") || exchange.getRequestURI().getRawQuery() != null
                    || origin != null && !origin.equals(origin().toString()) || site != null && !Set.of("same-origin", "none").contains(site)) { respond(exchange, 403, new byte[0], null); return; }
            respond(exchange, 200, bootstrap, "application/json;charset=UTF-8");
        });
        server.createContext("/place-images/", exchange -> {
            String key = exchange.getRequestURI().getRawPath().substring(1); Path object = objects.get(key);
            if (!exchange.getRequestMethod().equals("GET") || object == null || exchange.getRequestURI().getRawQuery() != null) { respond(exchange, 404, new byte[0], null); return; }
            objectGets.merge(key, 1, Integer::sum); respond(exchange, 200, Files.readAllBytes(object), "image/webp");
        });
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getRawPath(); byte[] content = preview.get(path);
            if (!exchange.getRequestMethod().equals("GET") || content == null || exchange.getRequestURI().getRawQuery() != null) { respond(exchange, 404, new byte[0], null); return; }
            respond(exchange, 200, content, path.endsWith(".js") ? "text/javascript;charset=UTF-8" : "text/html;charset=UTF-8");
        }); server.start();
    }
    URI origin() { return URI.create("https://localhost:" + server.getAddress().getPort()); }
    SSLContext clientTls() { return clientTls; }
    void backend(URI value) {
        if (!value.getScheme().equals("http") || !value.getHost().equals("127.0.0.1") || value.getPort() < 1 || !Objects.toString(value.getRawPath(), "").isEmpty()) throw new IllegalArgumentException("loopback backend only");
        backend = value;
    }
    void bootstrap(byte[] value) { bootstrap = value.clone(); }
    void preview(String path, byte[] bytes) { if (!Set.of("/", "/preview.js").contains(path)) throw new IllegalArgumentException("preview path"); preview.put(path, bytes.clone()); }
    void object(String key, Path path) { if (!key.matches("place-images/[A-Za-z0-9/_-]+\\.webp") || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("stored object only"); objects.put(key, path); }
    Map<String, Integer> objectGets() { return Map.copyOf(objectGets); }
    private void proxy(HttpExchange exchange) throws IOException {
        URI target = backend;
        if (target == null) { respond(exchange, 503, new byte[0], null); return; }
        try {
            String raw = exchange.getRequestURI().getRawPath(); String query = exchange.getRequestURI().getRawQuery();
            // Relative URI is taken from the HTTP parser; it cannot replace the fixed loopback origin.
            if (!raw.startsWith("/api/") || raw.contains("\\")) { respond(exchange, 400, new byte[0], null); return; }
            var request = HttpRequest.newBuilder(URI.create(target + raw + (query == null ? "" : "?" + query))).timeout(Duration.ofSeconds(20));
            exchange.getRequestHeaders().forEach((name, values) -> { if (!HOP.contains(name.toLowerCase(Locale.ROOT))) values.forEach(value -> request.header(name, value)); });
            byte[] input = exchange.getRequestBody().readNBytes(131073); if (input.length > 131072) { respond(exchange, 413, new byte[0], null); return; }
            var response = upstream.send(request.method(exchange.getRequestMethod(), input.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(input)).build(), HttpResponse.BodyHandlers.ofByteArray());
            response.headers().map().forEach((name, values) -> { if (!HOP.contains(name.toLowerCase(Locale.ROOT))) exchange.getResponseHeaders().put(name, new ArrayList<>(values)); });
            // Status, bytes and returned image URLs are never decoded or rewritten.
            exchange.sendResponseHeaders(response.statusCode(), response.body().length == 0 ? -1 : response.body().length); exchange.getResponseBody().write(response.body()); exchange.close();
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); respond(exchange, 503, new byte[0], null); }
    }
    static void respond(HttpExchange exchange, int status, byte[] bytes, String type) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        if (type != null) exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
    }
    @Override public void close() { bootstrap = new byte[0]; preview.clear(); objects.clear(); server.stop(0); executor.shutdownNow(); upstream.close(); }
}
