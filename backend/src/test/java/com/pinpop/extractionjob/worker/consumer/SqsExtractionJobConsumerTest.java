package com.pinpop.extractionjob.worker.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SqsExtractionJobConsumerTest {
    @Test void mapsCommittedOrDuplicateRetryAndTerminalResults() {
        var jobs = mock(RunExtractionJobUseCase.class);
        var codec = new ExtractionJobMessageCodec();
        var consumer = new SqsExtractionJobConsumer(codec, jobs);
        var id = UUID.randomUUID();
        var body = new String(codec.encode(id), StandardCharsets.UTF_8);
        when(jobs.run(id)).thenReturn(RunExtractionJobUseCase.Outcome.ACK,
                RunExtractionJobUseCase.Outcome.ACK, RunExtractionJobUseCase.Outcome.NACK_REQUEUE,
                RunExtractionJobUseCase.Outcome.REJECT_NO_REQUEUE);
        assertThat(consumer.handle(body)).isZero();
        assertThat(consumer.handle(body)).isZero();
        assertThat(consumer.handle(body)).isEqualTo(60);
        assertThat(consumer.handle(body)).isEqualTo(-1);
        when(jobs.run(id)).thenThrow(new IllegalStateException());
        assertThat(consumer.handle(body)).isEqualTo(60);
    }

    @Test void poisonNeverCallsTheUseCase() {
        var jobs = mock(RunExtractionJobUseCase.class);
        assertThat(new SqsExtractionJobConsumer(new ExtractionJobMessageCodec(), jobs).handle("{}")).isEqualTo(-1);
        verifyNoInteractions(jobs);
    }

    @Test void consumerScopeUsesOnlyTheSuppliedInternalCarrierAndClosesBeforeDisposition(){
        var seen=new java.util.ArrayList<String>();var closed=new java.util.concurrent.atomic.AtomicInteger();
        var traces=new com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext(){
            public Scope consumer(String value){seen.add(value);return new Scope(){public String traceparent(){return value;}public void close(){closed.incrementAndGet();}};}
        };
        var codec=new ExtractionJobMessageCodec();var jobs=mock(RunExtractionJobUseCase.class);
        when(jobs.run(any())).thenReturn(RunExtractionJobUseCase.Outcome.ACK);
        var consumer=new SqsExtractionJobConsumer(codec,jobs,traces);
        String body=new String(codec.encode(UUID.randomUUID()),StandardCharsets.UTF_8);
        assertThat(consumer.handle(body,"00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")).isZero();
        assertThat(consumer.handle(body,"private malformed carrier")).isZero();
        assertThat(seen).containsExactly("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01",null);assertThat(closed).hasValue(2);
    }
}
