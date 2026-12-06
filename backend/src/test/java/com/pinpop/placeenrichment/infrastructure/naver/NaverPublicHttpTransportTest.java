package com.pinpop.placeenrichment.infrastructure.naver;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.GZIPOutputStream;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.core5.http.message.BasicHeader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class NaverPublicHttpTransportTest {
    private static final String HTML = "<html><script>APOLLO_STATE__ = {\"ROOT_QUERY\":{}}</script>정상</html>";
    private static final Duration LIMIT = Duration.ofSeconds(2);
    private static DnsResolver loopback() {
        return new DnsResolver() {
            public InetAddress[] resolve(String host) throws UnknownHostException { return new InetAddress[]{InetAddress.getByName("127.0.0.1")}; }
            public String resolveCanonicalHostname(String host) { return host; }
        };
    }
    private static final class Server implements AutoCloseable {
        final HttpServer server; final ExecutorService executor = Executors.newFixedThreadPool(4);
        final AtomicInteger gets = new AtomicInteger(); final List<Map<String, List<String>>> headers = new CopyOnWriteArrayList<>();
        Server(int status, List<String> types, List<String> encodings, byte[] body) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); server.setExecutor(executor);
            server.createContext("/", request -> {
                gets.incrementAndGet(); headers.add(Map.copyOf(request.getRequestHeaders()));
                String path = request.getRequestURI().getPath();
                if (path.startsWith("/redirect")) {
                    int left = Integer.parseInt(path.substring(9));
                    request.getResponseHeaders().set("Location", left == 1 ? "/" : "/redirect" + (left - 1));
                    request.getResponseHeaders().set("Set-Cookie", "secret=not-forwarded"); request.sendResponseHeaders(302, -1);
                } else if (path.equals("/foreign")) {
                    request.getResponseHeaders().set("Location", "https://169.254.169.254/private"); request.sendResponseHeaders(302, -1);
                } else {
                    for (String type : types) request.getResponseHeaders().add("Content-Type", type);
                    for (String encoding : encodings) request.getResponseHeaders().add("Content-Encoding", encoding);
                    boolean noBody = status == 204 || status == 304;
                    request.sendResponseHeaders(status, noBody ? -1 : 0);
                    if (!noBody) try { request.getResponseBody().write(body); } catch (IOException cancelled) { }
                }
                request.close();
            }); server.start();
        }
        URI uri(String path) { return URI.create("http://fixture.invalid:" + server.getAddress().getPort() + path); }
        NaverPublicHttpTransport transport(ExecutorService workers) {
            return new NaverPublicHttpTransport(workers, uri -> {
                if (!uri.getHost().equals("fixture.invalid")) throw new NaverPublicHttpTransport.Failure(NaverPublicHttpTransport.Reason.INVALID_TARGET);
            }, loopback());
        }
        public void close() { server.stop(0); executor.shutdownNow(); }
    }
    private static byte[] gzip(byte[] input) throws IOException {
        var out = new ByteArrayOutputStream(); try (var gzip = new GZIPOutputStream(out)) { gzip.write(input); } return out.toByteArray();
    }
    @Test void sharedAcquisitionStartsAtExecutorSlotAndSharesItsDeadlineAcrossPages()throws Exception{
        try(var server=new Server(200,List.of("text/html"),List.of(),HTML.getBytes(StandardCharsets.UTF_8));
            var workers=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4));
            var callers=Executors.newVirtualThreadPerTaskExecutor()){
            var release=new CountDownLatch(1);var occupied=new CountDownLatch(1);
            workers.submit(()->{occupied.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
            assertThat(occupied.await(1,TimeUnit.SECONDS)).isTrue();
            var transport=server.transport(workers);var budget=new NaverPublicHttpTransport.Budget(Duration.ofSeconds(30),true);
            var deadline=new AtomicLong();
            var response=callers.submit(()->transport.fetchSearch(server.uri("/"),budget,()->deadline.set(budget.deadline())));
            try{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(workers.getQueue().isEmpty()&&System.nanoTime()<until)Thread.sleep(5);
                assertThat(workers.getQueue()).hasSize(1);Thread.sleep(1200);assertThat(server.gets).hasValue(0);
            }finally{release.countDown();}
            try(var page=response.get(3,TimeUnit.SECONDS)){assertThat(page.html()).isEqualTo(HTML);}
            // The per-GET deadline is four seconds, while the acquisition still has nearly all fifteen.
            assertThat(deadline.get()-System.nanoTime()).isBetween(TimeUnit.SECONDS.toNanos(2),TimeUnit.SECONDS.toNanos(4));
            long original=budget.deadline();assertThat(original-System.nanoTime()).isGreaterThan(TimeUnit.SECONDS.toNanos(14));
            try(var page=transport.fetchSearch(server.uri("/redirect1"),budget,()->{})){assertThat(page.physicalGets()).isEqualTo(2);}
            assertThat(budget.deadline()).isEqualTo(original);assertThat(budget.gets()).isEqualTo(3);
        }
    }
    @Test void queuedTimeoutProvesZeroDispatchAndReturnsPhysicalLeaseExactlyOnce()throws Exception{
        try(var server=new Server(200,List.of("text/html"),List.of(),HTML.getBytes(StandardCharsets.UTF_8));
            var workers=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4))){
            var release=new CountDownLatch(1);var occupied=new CountDownLatch(1);
            workers.submit(()->{occupied.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
            assertThat(occupied.await(1,TimeUnit.SECONDS)).isTrue();var transport=server.transport(workers);var checks=new AtomicInteger();
            try{
                for(int i=0;i<2;i++)assertThatThrownBy(()->transport.fetchSearch(server.uri("/"),new NaverPublicHttpTransport.Budget(Duration.ofMillis(100),true),checks::incrementAndGet))
                    .isInstanceOfSatisfying(NaverPublicHttpTransport.Failure.class,e->{assertThat(e.reason()).isEqualTo(NaverPublicHttpTransport.Reason.PERMIT_WAIT_TIMEOUT);assertThat(e.physicalGets()).isZero();});
                assertThat(server.gets).hasValue(0);assertThat(checks).hasValue(0);
            }finally{release.countDown();}
            try(var result=transport.fetchSearch(server.uri("/"),new NaverPublicHttpTransport.Budget(Duration.ofSeconds(3),true),checks::incrementAndGet)){
                assertThat(result.html()).isEqualTo(HTML);assertThat(server.gets).hasValue(1);assertThat(checks).hasValue(1);
            }
        }
    }
    @Test void executorStartingAfterTheWaitDeadlineStillProvesZeroDispatch()throws Exception{
        try(var server=new Server(200,List.of("text/html"),List.of(),HTML.getBytes(StandardCharsets.UTF_8));
            var workers=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4)){
                // Complete the actual submitted FutureTask before submit returns, at the boundary
                // where execution has started but its first budget check forbids any dispatch.
                @Override public void execute(Runnable task){
                    try{Thread.sleep(120);}catch(InterruptedException e){Thread.currentThread().interrupt();}
                    task.run();
                }
            }){
            var checks=new AtomicInteger();var transport=server.transport(workers);
            assertThatThrownBy(()->transport.fetchSearch(server.uri("/"),new NaverPublicHttpTransport.Budget(Duration.ofMillis(30),true),checks::incrementAndGet))
                .isInstanceOfSatisfying(NaverPublicHttpTransport.Failure.class,e->{
                    assertThat(e.reason()).isEqualTo(NaverPublicHttpTransport.Reason.PERMIT_WAIT_TIMEOUT);assertThat(e.uncertain()).isFalse();
                });
            assertThat(checks).hasValue(0);assertThat(server.gets).hasValue(0);
            try(var page=transport.fetchSearch(server.uri("/"),new NaverPublicHttpTransport.Budget(Duration.ofSeconds(3),true),checks::incrementAndGet)){
                assertThat(page.html()).isEqualTo(HTML);assertThat(checks).hasValue(1);
            }
        }
    }
    @ParameterizedTest @ValueSource(ints={2,4})
    void slowDnsRetainsEveryPhysicalSlotAfterCallerTimeout(int capacity)throws Exception{
        var release=new CountDownLatch(1);var entered=new AtomicInteger();
        var workers=new ThreadPoolExecutor(capacity,capacity,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(capacity));
        try{
            var transport=new NaverPublicHttpTransport(workers,uri->{},new DnsResolver(){
                public InetAddress[] resolve(String host)throws UnknownHostException{
                    entered.incrementAndGet();boolean interrupted=false;
                    while(release.getCount()>0)try{release.await();}catch(InterruptedException ignored){interrupted=true;}
                    if(interrupted)Thread.currentThread().interrupt();return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
                }
                public String resolveCanonicalHostname(String host){return host;}
            },capacity);
            for(int i=0;i<capacity;i++)assertThatThrownBy(()->transport.fetchSearch(URI.create("http://fixture.invalid/"),new NaverPublicHttpTransport.Budget(Duration.ofMillis(200),true),()->{}))
                .isInstanceOfSatisfying(NaverPublicHttpTransport.Failure.class,e->assertThat(e.reason()).isEqualTo(NaverPublicHttpTransport.Reason.TIMEOUT));
            assertThat(entered).hasValue(capacity);
            assertThatThrownBy(()->transport.fetchSearch(URI.create("http://fixture.invalid/"),new NaverPublicHttpTransport.Budget(Duration.ofMillis(100),true),()->{throw new AssertionError("no slot");}))
                .isInstanceOfSatisfying(NaverPublicHttpTransport.Failure.class,e->assertThat(e.reason()).isEqualTo(NaverPublicHttpTransport.Reason.PERMIT_WAIT_TIMEOUT));
            assertThat(entered).hasValue(capacity);
        }finally{release.countDown();workers.shutdownNow();assertThat(workers.awaitTermination(3,TimeUnit.SECONDS)).isTrue();}
    }
    @Test void acceptsStrictUtf8AndOneGzipAndReleasesTransientText() throws Exception {
        for (boolean compressed : List.of(false, true)) {
            byte[] bytes = HTML.getBytes(StandardCharsets.UTF_8);
            try (var server = new Server(200, List.of("Text/HTML; charset=\"UTF-8\""), compressed ? List.of("gzip") : List.of(), compressed ? gzip(bytes) : bytes);
                 var workers = Executors.newFixedThreadPool(2)) {
                var response = server.transport(workers).fetch(server.uri("/"), LIMIT, () -> { });
                assertThat(response.html()).isEqualTo(HTML); assertThat(response.physicalGets()).isOne();
                assertThat(response.decodedBytes()).isEqualTo(bytes.length);
                assertThat(response.toString()).doesNotContain("ROOT_QUERY", "fixture.invalid");
                response.close(); assertThat(response.html()).isNull(); assertThat(response.page()).isNull();
            }
        }
    }
    @ParameterizedTest @ValueSource(ints = {204, 206, 304, 403, 429, 500})
    void refusesEveryNon200EvenWhenBodyContainsValidJson(int status) throws Exception {
        try (var server = new Server(status, List.of("text/html"), List.of(), HTML.getBytes(StandardCharsets.UTF_8)); var workers = Executors.newFixedThreadPool(2)) {
            assertThatThrownBy(() -> server.transport(workers).fetch(server.uri("/"), LIMIT, () -> { })).isInstanceOf(NaverPublicHttpTransport.Failure.class);
            assertThat(server.gets).hasValue(1);
        }
    }
    @Test void invalidTypesAndEncodingsAreRejectedFromActualLoopbackResponses() throws Exception {
        List<List<String>> types = List.of(List.of(), List.of("text/html", "text/html"), List.of("application/json"),
            List.of("text/html; charset=latin1"), List.of("text/html; charset=UTF-8; charset=UTF-8"),
            List.of("text/html; charset=UTF-8; CHARSET=latin1"), List.of("text/html; charset=\"UTF-8"));
        for (var type : types) try (var server = new Server(200, type, List.of(), HTML.getBytes(StandardCharsets.UTF_8)); var workers = Executors.newFixedThreadPool(2)) {
            assertThatThrownBy(() -> server.transport(workers).fetch(server.uri("/"), LIMIT, () -> { })).isInstanceOf(NaverPublicHttpTransport.Failure.class);
        }
        for (var encoding : List.of(List.of("br"), List.of("gzip, identity"), List.of("gzip", "identity")))
            try (var server = new Server(200, List.of("text/html"), encoding, HTML.getBytes(StandardCharsets.UTF_8)); var workers = Executors.newFixedThreadPool(2)) {
                assertThatThrownBy(() -> server.transport(workers).fetch(server.uri("/"), LIMIT, () -> { })).isInstanceOf(NaverPublicHttpTransport.Failure.class);
            }
    }
    @Test void malformedUtf8BrokenGzipAndBothIndependentSixMibCapsAreRejected() throws Exception {
        byte[] large = new byte[NaverPublicHttpTransport.LIMIT + 1]; Arrays.fill(large, (byte) 'x');
        byte[] valid = gzip(HTML.getBytes(StandardCharsets.UTF_8)); byte[] corrupt = valid.clone(); corrupt[corrupt.length - 8] ^= 1;
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        List<byte[]> payloads = List.of(new byte[]{(byte) 0xc3, 0x28}, new byte[]{31, (byte) 139, 8}, corrupt, trailing, large, gzip(large));
        for (int i = 0; i < payloads.size(); i++) {
            List<String> encoding = i == 0 || i == 4 ? List.of() : List.of("gzip");
            try (var server = new Server(200, List.of("text/html"), encoding, payloads.get(i)); var workers = Executors.newFixedThreadPool(2)) {
                assertThatThrownBy(() -> server.transport(workers).fetch(server.uri("/"), LIMIT, () -> { })).isInstanceOf(NaverPublicHttpTransport.Failure.class);
            }
        }
    }
    @Test void atMostThreeRedirectsAndNoCredentialsOnAnyHop() throws Exception {
        try (var server = new Server(200, List.of("text/html"), List.of(), HTML.getBytes(StandardCharsets.UTF_8)); var workers = Executors.newFixedThreadPool(2)) {
            var transport = server.transport(workers); var checks = new AtomicInteger();
            try (var response = transport.fetch(server.uri("/redirect3"), LIMIT, checks::incrementAndGet)) {
                assertThat(response.physicalGets()).isEqualTo(4); assertThat(checks).hasValue(4);
            }
            server.gets.set(0);
            assertThatThrownBy(() -> transport.fetch(server.uri("/redirect4"), LIMIT, () -> { })).isInstanceOf(NaverPublicHttpTransport.Failure.class);
            assertThat(server.gets).hasValue(4);
            server.gets.set(0);
            assertThatThrownBy(() -> transport.fetch(server.uri("/foreign"), LIMIT, () -> { })).isInstanceOf(NaverPublicHttpTransport.Failure.class);
            assertThat(server.gets).hasValue(1);
            for (var headers : server.headers) assertThat(headers.keySet()).noneMatch(key -> Set.of("authorization", "cookie", "referer").contains(key.toLowerCase(Locale.ROOT)));
        }
    }
    @ParameterizedTest @ValueSource(strings = {"http://search.naver.com/search.naver", "https://naver.com/search.naver", "https://search.naver.com.evil.test/", "https://user:pass@search.naver.com/", "https://search.naver.com:8443/", "https://search.naver.com/#fragment"})
    void exactPublicTargetGate(String url) {
        assertThatThrownBy(() -> NaverPublicHttpTransport.validate(URI.create(url))).isInstanceOf(NaverPublicHttpTransport.Failure.class).hasMessageNotContaining(url);
    }
    @ParameterizedTest @ValueSource(strings = {"127.0.0.1", "10.0.0.1", "169.254.169.254", "100.64.0.1", "192.0.2.1", "198.51.100.1", "203.0.113.1", "::1", "fd00::1", "2001:db8::1", "2002:7f00:1::"})
    void specialUseDnsAddressesAreDenied(String ip) throws Exception { assertThat(NaverPublicHttpTransport.publicAddress(InetAddress.getByName(ip))).isFalse(); }
    @Test void dispatchRightsFailureIsNotReclassifiedAndMakesNoHttpCall() throws Exception {
        try (var server = new Server(200, List.of("text/html"), List.of(), HTML.getBytes(StandardCharsets.UTF_8)); var workers = Executors.newFixedThreadPool(2)) {
            RuntimeException fence = new IllegalStateException("fence");
            assertThatThrownBy(() -> server.transport(workers).fetch(server.uri("/"), LIMIT, () -> { throw fence; })).isSameAs(fence);
            assertThat(server.gets).hasValue(0);
        }
    }
    @Test void wholeDeadlineIncludesUninterruptibleDnsAndDoesNotCreateUnboundedWorkers() throws Exception {
        CountDownLatch release = new CountDownLatch(1); AtomicInteger entered = new AtomicInteger();
        var workers = Executors.newFixedThreadPool(2);
        try {
            var transport = new NaverPublicHttpTransport(workers, uri -> { }, new DnsResolver() {
                public InetAddress[] resolve(String host) throws UnknownHostException {
                    entered.incrementAndGet(); boolean interrupted = false;
                    while (release.getCount() != 0) try { release.await(); } catch (InterruptedException ignored) { interrupted = true; }
                    if (interrupted) Thread.currentThread().interrupt(); return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
                }
                public String resolveCanonicalHostname(String host) { return host; }
            });
            for (int i = 0; i < 2; i++) assertThatThrownBy(() -> transport.fetch(URI.create("http://fixture.invalid/"), Duration.ofMillis(100), () -> { }))
                .isInstanceOfSatisfying(NaverPublicHttpTransport.Failure.class, e -> assertThat(e.reason()).isEqualTo(NaverPublicHttpTransport.Reason.TIMEOUT));
            assertThat(entered).hasValue(2);
            assertThatThrownBy(() -> transport.fetch(URI.create("http://fixture.invalid/"), Duration.ofMillis(100), () -> { }))
                .isInstanceOfSatisfying(NaverPublicHttpTransport.Failure.class, e -> assertThat(e.reason()).isEqualTo(NaverPublicHttpTransport.Reason.BUSY));
            assertThat(entered).hasValue(2);
        } finally { release.countDown(); workers.shutdownNow(); assertThat(workers.awaitTermination(3, TimeUnit.SECONDS)).isTrue(); }
    }
}
