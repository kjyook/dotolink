package com.pinpop.auth.infrastructure.messaging.account;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

class SqsUnlinkQueueTest {
    private static final String URL = "https://sqs.ap-northeast-2.amazonaws.com/123456789012/pinpop-prod-auth-unlink";
    private final SqsClient client = mock(SqsClient.class);
    private final SqsUnlinkQueue queue = new SqsUnlinkQueue(client, URL, URL + "-dlq");
    private final SqsUnlinkQueue.Delivery delivery = new SqsUnlinkQueue.Delivery("private-body", "private-receipt", "1000");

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
                && r.waitTimeSeconds() == 20 && r.visibilityTimeout() == 360
                && r.messageSystemAttributeNames().contains(MessageSystemAttributeName.SENT_TIMESTAMP)));
        assertThat(queue.send("body", 0, Duration.ofSeconds(5), () -> false)).isFalse();
        verify(client, never()).sendMessage(any(SendMessageRequest.class));
    }
    @Test void finalEligibilityIsCheckedAgainAtTransmissionAfterPreparation() {
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        var attributes = new software.amazon.awssdk.core.interceptor.ExecutionAttributes()
                .putAttribute(SqsUnlinkQueue.SEND_ELIGIBILITY, allowed::get);
        var interceptor = new SqsUnlinkQueue.FinalEligibility();
        interceptor.beforeTransmission(null, attributes);
        allowed.set(false);
        assertThatThrownBy(() -> interceptor.beforeTransmission(null, attributes))
                .isInstanceOf(IllegalStateException.class).hasMessage("SQS_SEND_NOT_ELIGIBLE");
    }

}
