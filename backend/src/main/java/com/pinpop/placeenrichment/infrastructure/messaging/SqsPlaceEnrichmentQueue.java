package com.pinpop.placeenrichment.infrastructure.messaging;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext;
import java.util.function.BooleanSupplier;
import software.amazon.awssdk.auth.credentials.ContainerCredentialsProvider;
import software.amazon.awssdk.core.retry.RetryPolicy;
import software.amazon.awssdk.core.interceptor.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

/** Feature-owned SQS I/O. Errors and delivery handles never escape into diagnostics. */
public final class SqsPlaceEnrichmentQueue implements AutoCloseable {
    public static final int VISIBILITY_SECONDS = 1260;
    static final ExecutionAttribute<BooleanSupplier> SEND_ELIGIBILITY = new ExecutionAttribute<>("pinpop-place-enrichment-sqs-send-eligibility");
    static final class FinalEligibility implements ExecutionInterceptor {
        @Override public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
            BooleanSupplier eligible = attributes.getAttribute(SEND_ELIGIBILITY);
            if (eligible != null && (Thread.currentThread().isInterrupted() || !eligible.getAsBoolean()))
                throw new IllegalStateException("SQS_SEND_NOT_ELIGIBLE");
        }
    }
    private final SqsClient client;
    private final String queueUrl;
    private final String deadLetterUrl;
    private final String queueArn;

    public SqsPlaceEnrichmentQueue(SqsClient client, String queueUrl, String deadLetterUrl) {
        this.client = java.util.Objects.requireNonNull(client);
        this.queueUrl = queueUrl;
        this.deadLetterUrl = deadLetterUrl;
        URI uri = URI.create(queueUrl);
        String[] path = uri.getPath().split("/");
        if (!"https".equals(uri.getScheme()) || !"sqs.ap-northeast-2.amazonaws.com".equals(uri.getHost())
                || uri.getPort() != -1 || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || path.length != 3 || !path[1].matches("[0-9]{12}")
                || !"pinpop-prod-place-enrichment".equals(path[2]) || !queueUrl.concat("-dlq").equals(deadLetterUrl)) {
            throw new IllegalArgumentException("invalid enrichment SQS queue configuration");
        }
        this.queueArn = "arn:aws:sqs:ap-northeast-2:" + path[1] + ":" + path[2];
    }

    public static SqsPlaceEnrichmentQueue production(String queueUrl, String deadLetterUrl) {
        SqsClient client = SqsClient.builder().region(Region.AP_NORTHEAST_2)
                .endpointOverride(URI.create("https://sqs.ap-northeast-2.amazonaws.com"))
                .credentialsProvider(ContainerCredentialsProvider.builder().build())
                .overrideConfiguration(c -> c.addExecutionInterceptor(new FinalEligibility()).retryPolicy(RetryPolicy.none())
                        .apiCallTimeout(Duration.ofSeconds(5)).apiCallAttemptTimeout(Duration.ofSeconds(5)))
                .build();
        try { return new SqsPlaceEnrichmentQueue(client, queueUrl, deadLetterUrl); }
        catch (RuntimeException failure) { client.close(); throw failure; }
    }

    public boolean send(String body, int delaySeconds, Duration budget, BooleanSupplier eligible) {
        return send(body, delaySeconds, budget, eligible, null);
    }

    public boolean send(String body, int delaySeconds, Duration budget, BooleanSupplier eligible, String traceparent) {
        return sendTo(queueUrl, body, delaySeconds, budget, eligible, traceparent);
    }

    private boolean sendTo(String target, String body, int delay, Duration budget, BooleanSupplier eligible, String traceparent) {
        try {
            if (budget.isNegative() || budget.isZero() || !eligible.getAsBoolean()
                    || Thread.currentThread().isInterrupted()) return false;
            long deadline = System.nanoTime() + budget.toNanos();
            String carrier = PlaceEnrichmentTraceContext.normalize(traceparent);
            var response = client.sendMessage(SendMessageRequest.builder().queueUrl(target)
                    .messageBody(body).delaySeconds(delay)
                    .messageAttributes(carrier == null ? Map.of() : Map.of("traceparent",
                            MessageAttributeValue.builder().dataType("String").stringValue(carrier).build()))
                    .overrideConfiguration(c -> c.apiCallTimeout(budget).apiCallAttemptTimeout(budget)
                            .putExecutionAttribute(SEND_ELIGIBILITY,
                                    () -> System.nanoTime() < deadline && eligible.getAsBoolean())).build());
            return response != null && response.messageId() != null && !response.messageId().isBlank();
        } catch (RuntimeException failure) { return false; }
    }

    public List<Delivery> receive() {
        try {
            return client.receiveMessage(ReceiveMessageRequest.builder().queueUrl(queueUrl)
                    .maxNumberOfMessages(1).waitTimeSeconds(20).visibilityTimeout(VISIBILITY_SECONDS)
                    .messageSystemAttributeNames(MessageSystemAttributeName.SENT_TIMESTAMP)
                    .messageAttributeNames("traceparent")
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(25))
                            .apiCallAttemptTimeout(Duration.ofSeconds(25))).build())
                    .messages().stream().map(m -> new Delivery(m.body(), m.receiptHandle(),
                            m.attributes().get(MessageSystemAttributeName.SENT_TIMESTAMP), readTraceparent(m))).toList();
        } catch (RuntimeException failure) { throw new IllegalStateException("SQS_RECEIVE_FAILED"); }
    }

    public boolean delete(Delivery delivery) {
        try {
            client.deleteMessage(DeleteMessageRequest.builder().queueUrl(queueUrl)
                    .receiptHandle(delivery.receiptHandle()).build());
            return true;
        } catch (RuntimeException failure) { return false; }
    }

    public boolean defer(Delivery delivery, int seconds) {
        try {
            client.changeMessageVisibility(ChangeMessageVisibilityRequest.builder().queueUrl(queueUrl)
                    .receiptHandle(delivery.receiptHandle())
                    .visibilityTimeout(Math.max(1, Math.min(43_200, seconds))).build());
            return true;
        } catch (RuntimeException failure) { return false; }
    }

    public boolean deadLetter(Delivery delivery) {
        return sendTo(deadLetterUrl, delivery.body(), 0, Duration.ofSeconds(5), () -> true, delivery.traceparent())
                && delete(delivery);
    }

    public boolean ready() {
        try {
            var response = client.getQueueAttributes(GetQueueAttributesRequest.builder().queueUrl(queueUrl)
                    .attributeNames(QueueAttributeName.QUEUE_ARN)
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofMillis(750))
                            .apiCallAttemptTimeout(Duration.ofMillis(750))).build());
            return queueArn.equals(response.attributes().get(QueueAttributeName.QUEUE_ARN));
        } catch (RuntimeException failure) { return false; }
    }

    @Override public void close() { client.close(); }

    private static String readTraceparent(software.amazon.awssdk.services.sqs.model.Message message) {
        var value = message.messageAttributes().get("traceparent");
        return value != null && "String".equals(value.dataType())
                ? PlaceEnrichmentTraceContext.normalize(value.stringValue()) : null;
    }

    public record Delivery(String body, String receiptHandle, String sentTimestamp, String traceparent) {
        public Delivery(String body, String receiptHandle, String sentTimestamp) { this(body, receiptHandle, sentTimestamp, null); }
        public Delivery { traceparent = PlaceEnrichmentTraceContext.normalize(traceparent); }
        @Override public String toString() { return "SqsDelivery[redacted]"; }
    }
}
