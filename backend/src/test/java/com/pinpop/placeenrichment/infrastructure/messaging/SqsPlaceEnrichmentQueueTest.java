package com.pinpop.placeenrichment.infrastructure.messaging;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

class SqsPlaceEnrichmentQueueTest {
    private static final String URL = "https://sqs.ap-northeast-2.amazonaws.com/123456789012/pinpop-prod-place-enrichment";
    private final SqsClient client = mock(SqsClient.class);
    private final SqsPlaceEnrichmentQueue queue = new SqsPlaceEnrichmentQueue(client, URL, URL + "-dlq");
    private final SqsPlaceEnrichmentQueue.Delivery delivery = new SqsPlaceEnrichmentQueue.Delivery("private-body", "private-receipt", "1000");

    @Test void deadLetterIsConfirmedBeforeDeletingTheOriginal() {
        when(client.sendMessage(any(SendMessageRequest.class))).thenReturn(SendMessageResponse.builder().messageId("accepted").build());
        assertThat(queue.deadLetter(delivery)).isTrue();
        var order = inOrder(client);
        order.verify(client).sendMessage(argThat((SendMessageRequest r) -> r.queueUrl().equals(URL + "-dlq") && r.messageBody().equals("private-body")));
        order.verify(client).deleteMessage(argThat((DeleteMessageRequest r) -> r.queueUrl().equals(URL) && r.receiptHandle().equals("private-receipt")));
        assertThat(delivery.toString()).doesNotContain("private-body", "private-receipt");
    }

    @Test void unknownSendLeavesTheOriginalAndFailedDeleteRemainsRetryable() {
        when(client.sendMessage(any(SendMessageRequest.class))).thenThrow(new IllegalStateException("private error"));
        assertThat(queue.deadLetter(delivery)).isFalse();
        verify(client, never()).deleteMessage(any(DeleteMessageRequest.class));
        when(client.sendMessage(any(SendMessageRequest.class))).thenReturn(SendMessageResponse.builder().messageId("accepted").build());
        when(client.deleteMessage(any(DeleteMessageRequest.class))).thenThrow(new IllegalStateException());
        assertThat(queue.deadLetter(delivery)).isFalse();
    }

    @Test void receiveUsesOneSlotLongPollingAndTheConfiguredVisibility() {
        when(client.receiveMessage(any(ReceiveMessageRequest.class))).thenReturn(ReceiveMessageResponse.builder().build());
        assertThat(queue.receive()).isEmpty();
        verify(client).receiveMessage(argThat((ReceiveMessageRequest r) -> r.maxNumberOfMessages() == 1
                && r.waitTimeSeconds() == 20 && r.visibilityTimeout() == 1260
                && r.messageSystemAttributeNames().contains(MessageSystemAttributeName.SENT_TIMESTAMP)));
        assertThat(queue.send("body", 0, Duration.ofSeconds(5), () -> false)).isFalse();
        verify(client, never()).sendMessage(any(SendMessageRequest.class));
    }
    @Test void finalEligibilityIsCheckedAgainAtTransmissionAfterPreparation() {
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        var attributes = new software.amazon.awssdk.core.interceptor.ExecutionAttributes()
                .putAttribute(SqsPlaceEnrichmentQueue.SEND_ELIGIBILITY, allowed::get);
        var interceptor = new SqsPlaceEnrichmentQueue.FinalEligibility();
        interceptor.beforeTransmission(null, attributes);
        allowed.set(false);
        assertThatThrownBy(() -> interceptor.beforeTransmission(null, attributes))
                .isInstanceOf(IllegalStateException.class).hasMessage("SQS_SEND_NOT_ELIGIBLE");
    }


    @Test void traceparentIsTheOnlySelectedAttributeAndMalformedContextNeverChangesTheBody() {
        String carrier = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        for (String datatype : java.util.List.of("String", "String.private", "Number")) {
            when(client.receiveMessage(any(ReceiveMessageRequest.class))).thenReturn(ReceiveMessageResponse.builder()
                    .messages(software.amazon.awssdk.services.sqs.model.Message.builder().body("private-body").receiptHandle("receipt")
                            .attributes(java.util.Map.of(MessageSystemAttributeName.SENT_TIMESTAMP, "1000"))
                            .messageAttributes(java.util.Map.of("traceparent", MessageAttributeValue.builder().dataType(datatype).stringValue(carrier).build())).build()).build());
            var received = queue.receive().getFirst();
            assertThat(received.body()).isEqualTo("private-body");
            assertThat(received.traceparent()).isEqualTo(datatype.equals("String") ? carrier : null);
        }
        verify(client, times(3)).receiveMessage(argThat((ReceiveMessageRequest request) ->
                request.messageAttributeNames().equals(java.util.List.of("traceparent"))
                    && request.messageSystemAttributeNames().equals(java.util.List.of(MessageSystemAttributeName.SENT_TIMESTAMP))));
        assertThat(new SqsPlaceEnrichmentQueue.Delivery("body", "receipt", "1000", "private malformed value").traceparent()).isNull();
    }

    @Test void dlqCopiesOnlyCanonicalContextAndConfirmsBeforeDelete() {
        String carrier = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        when(client.sendMessage(any(SendMessageRequest.class))).thenReturn(SendMessageResponse.builder().messageId("accepted").build());
        assertThat(queue.deadLetter(new SqsPlaceEnrichmentQueue.Delivery("body", "receipt", "1000", carrier))).isTrue();
        var ordered = inOrder(client);
        ordered.verify(client).sendMessage(argThat((SendMessageRequest request) -> request.messageBody().equals("body")
                && request.messageAttributes().keySet().equals(java.util.Set.of("traceparent"))
                && request.messageAttributes().get("traceparent").dataType().equals("String")
                && request.messageAttributes().get("traceparent").stringValue().equals(carrier)));
        ordered.verify(client).deleteMessage(any(DeleteMessageRequest.class));
        clearInvocations(client);
        assertThat(queue.send("body", 0, java.time.Duration.ofSeconds(5), () -> true, "malformed")).isTrue();
        verify(client).sendMessage(argThat((SendMessageRequest request) -> request.messageAttributes().isEmpty()));
    }
}
