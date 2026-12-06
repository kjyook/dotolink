package com.pinpop.placeenrichment.worker.messaging;
import java.nio.charset.StandardCharsets;
import static com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.NEUTRAL;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.placeenrichment.worker.consumer.*;
import com.pinpop.placeenrichment.application.port.in.consume.*;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.*;
import org.springframework.amqp.core.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class NeutralEnrichmentDeliveryTest {
    static final UUID ID=UUID.fromString("6b4fd3e6-0c7b-47c7-9ae0-6b9d9013a7a2");static final Instant AT=Instant.parse("2026-10-17T00:00:00Z");
    static final String BODY="{\"schemaVersion\":\"place-enrichment-request.v2\",\"jobId\":\""+ID+"\",\"profile\":\"naver-direct-enrichment.v1\",\"requestedAt\":\""+AT+"\"}";
    static Message message(String body){var p=new MessageProperties();p.setContentType("application/json");p.setContentEncoding("UTF-8");p.setDeliveryMode(null);p.setReceivedDeliveryMode(MessageDeliveryMode.PERSISTENT);p.setMessageId(ID.toString());p.setTimestamp(Date.from(AT));p.setDeliveryTag(7);p.setHeader(StrictPlaceEnrichmentMessagePropertiesConverter.EXACT_PROPERTIES_HEADER,true);return new Message(body.getBytes(StandardCharsets.UTF_8),p);}
    @Test void neutralWireIsClosedWithNoSyntheticProviderAndBoundedBytes(){
        var decoder=new PlaceEnrichmentRequestDecoder();var decoded=decoder.decode(message(BODY));assertThat(decoded.profile()).isEqualTo(NEUTRAL);assertThat(decoded.providerPlaceId()).isNull();
        for(String invalid:List.of(BODY.replace("v2","v1"),BODY.replace("naver-direct-enrichment.v1","other"),BODY.replace("}",",\"provider\":\"NAVER\"}"),BODY.replace("}",",\"jobId\":\""+ID+"\"}"),BODY+"{}",BODY+" ".repeat(1025-BODY.length()),BODY.replace("00:00:00Z","00:00:00.000Z")))
            assertThatThrownBy(()->decoder.decode(message(invalid))).isInstanceOf(PlaceEnrichmentRequestDecoder.TransportPoison.class);
        assertThat(decoder.decode(message(BODY+" ".repeat(1024-BODY.length())))).isEqualTo(decoded);
    }
    @Test void neutralDownReadinessWaitsOnlyOneFiveSecondProbeUsingActualProfile()throws Exception{
        var consumer=mock(ConsumePlaceEnrichmentJobUseCase.class);var ready=new PlaceEnrichmentConsumerReadiness();var probes=new AtomicInteger();var sleeps=new ArrayList<Duration>();
        var prerequisites=new PlaceEnrichmentConsumerPrerequisites(){public Check check(){throw new AssertionError("global profile must not decide this delivery");}public Check check(String profile){assertThat(profile).isEqualTo(NEUTRAL);probes.incrementAndGet();return Check.down(HoldReason.PROVIDER_NOT_READY);}};
        var listener=new RabbitPlaceEnrichmentListener(new PlaceEnrichmentRequestDecoder(),consumer,new ManualPlaceEnrichmentDelivery(),prerequisites,ready,new PlaceEnrichmentConsumerHoldRecovery(prerequisites,ready,sleeps::add),ObservePlaceEnrichmentConsumerUseCase.noop());
        var channel=mock(com.rabbitmq.client.Channel.class);listener.receive(message(BODY),channel);verify(channel).basicNack(7,false,true);verifyNoInteractions(consumer);assertThat(probes).hasValue(2);assertThat(sleeps).containsExactly(Duration.ofSeconds(5));
    }
    @Test void neutralUncertainCommitHasAtMostSixReconcileDecisionsThenNack()throws Exception{
        var consumer=mock(ConsumePlaceEnrichmentJobUseCase.class);var state=new HoldState(ID,1,UUID.randomUUID(),HoldState.Kind.FINAL_WRITE,NEUTRAL);
        when(consumer.consume(any())).thenReturn(Consumption.hold(HoldReason.DATABASE_NOT_READY,state));when(consumer.reconcile(state)).thenReturn(HoldResolution.retry(HoldReason.DATABASE_NOT_READY));
        var ready=new PlaceEnrichmentConsumerReadiness();PlaceEnrichmentConsumerPrerequisites prerequisites=PlaceEnrichmentConsumerPrerequisites.Check::up;var sleeps=new ArrayList<Duration>();
        var listener=new RabbitPlaceEnrichmentListener(new PlaceEnrichmentRequestDecoder(),consumer,new ManualPlaceEnrichmentDelivery(),prerequisites,ready,new PlaceEnrichmentConsumerHoldRecovery(prerequisites,ready,sleeps::add),ObservePlaceEnrichmentConsumerUseCase.noop());
        var channel=mock(com.rabbitmq.client.Channel.class);listener.receive(message(BODY),channel);verify(channel).basicNack(7,false,true);verify(consumer,times(6)).reconcile(state);verify(channel,never()).basicAck(anyLong(),anyBoolean());assertThat(sleeps).hasSize(6);
    }
}
