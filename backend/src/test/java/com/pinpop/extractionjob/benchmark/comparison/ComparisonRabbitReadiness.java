package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Startup-only wait for real management counters; missing observations never become zero. */
final class ComparisonRabbitReadiness {
    private static final ObjectMapper JSON = new ObjectMapper();
    static void await(HttpClient client, JsonNode rabbit, Duration budget) throws Exception {
        int port = ComparisonRuntimeSettings.port(rabbit, "managementPort");
        if (!rabbit.path("vhost").asText().matches("/w5-[a-z0-9-]{1,100}") || budget.isNegative() || budget.isZero()
                || budget.compareTo(Duration.ofSeconds(8)) > 0) throw unavailable();
        String auth = Base64.getEncoder().encodeToString((rabbit.path("username").asText() + ":"
                + rabbit.path("password").asText()).getBytes(StandardCharsets.UTF_8));
        long deadline = System.nanoTime() + budget.toNanos();
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw unavailable();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                    + "/api/queues/" + java.net.URLEncoder.encode(rabbit.path("vhost").asText(), java.nio.charset.StandardCharsets.UTF_8) + "/pinpop.extraction.jobs.v1.ready?columns=name,vhost,messages_ready,messages_unacknowledged"))
                    .header("Authorization", "Basic " + auth).header("Accept", "application/json")
                    .timeout(Duration.ofNanos(Math.min(remaining, TimeUnit.SECONDS.toNanos(2)))).GET().build();
            var exchange = client.sendAsync(request, ignored -> new LimitedBody());
            HttpResponse<byte[]> response;
            try { response = exchange.get(Math.min(deadline - System.nanoTime(), TimeUnit.SECONDS.toNanos(2)), TimeUnit.NANOSECONDS); }
            finally { exchange.cancel(true); }
            if (response.statusCode() != 200 || System.nanoTime() >= deadline) throw unavailable();
            JsonNode sample = JSON.readTree(response.body());
            if (!sample.path("name").asText().equals("pinpop.extraction.jobs.v1.ready")
                    || !sample.path("vhost").asText().equals(rabbit.path("vhost").asText())) throw unavailable();
            boolean missing = false;
            for (String key : List.of("messages_ready", "messages_unacknowledged")) {
                JsonNode count = sample.path(key);
                if (count.isMissingNode()) missing = true;
                else if (!count.isIntegralNumber() || !count.canConvertToLong() || count.asLong() < 0
                        || count.asLong() > 9_007_199_254_740_991L) throw unavailable();
            }
            if (!missing) return;
            // Only an absent initial statistic is retryable; malformed/error responses fail.
            remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw unavailable();
            TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)));
        }
    }
    static void physicalIdentity(org.springframework.context.ConfigurableApplicationContext context,JsonNode rabbit)throws Exception{
        for(String name:List.of("extractionJobConsumerConnectionFactory","extractionJobPublisherConnectionFactory","extractionJobControlConnectionFactory")){
            var factory=context.getBean(name,org.springframework.amqp.rabbit.connection.ConnectionFactory.class);
            try(var connection=factory.createConnection()){
            Object actual=connection.getDelegate().getServerProperties().get("cluster_name");
            if(actual==null||!actual.toString().equals(rabbit.path("clusterName").asText()))throw unavailable();
            }
        }
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private int bytes;
        private boolean failed;
        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        public void onSubscribe(Flow.Subscription value) { subscription = value; delegate.onSubscribe(value); }
        public void onNext(List<ByteBuffer> items) {
            if (failed) return;
            for (ByteBuffer item : items) {
                if (item.remaining() > 8192 - bytes) {
                    failed = true; subscription.cancel(); delegate.onError(unavailable()); return;
                }
                bytes += item.remaining();
            }
            delegate.onNext(items);
        }
        public void onError(Throwable error) { if (!failed) delegate.onError(error); }
        public void onComplete() { if (!failed) delegate.onComplete(); }
    }
    private static IOException unavailable() { return new IOException("pilot Rabbit statistics unavailable at startup"); }
    private ComparisonRabbitReadiness() { }
}
