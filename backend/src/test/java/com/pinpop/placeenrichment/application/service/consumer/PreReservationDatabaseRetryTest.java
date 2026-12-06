package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PreReservationDatabaseRetryTest {
    final NeutralEnrichmentTransactions direct=new NeutralEnrichmentTransactions(){
        public <T>T read(Supplier<T> work){return work.get();}
        public <T>T write(Supplier<T> work){return work.get();}
    };
    @Test void recoversOnlyOnceAndRechecksOwnerAndAuthorityInsideTheRetry(){
        var worker=mock(SharedEnrichmentWorkerStore.class);var job=mock(SharedEnrichmentStore.Job.class);
        when(job.id()).thenReturn(UUID.randomUUID());when(worker.retryableBeforeReservation(job)).thenReturn(true);
        var authority=new AtomicInteger();var calls=new AtomicInteger();
        var tx=new PreReservationDatabaseRetry(direct,worker,job,System.nanoTime()+5_000_000_000L,
            SharedEnrichmentTelemetry.noop(),()->{authority.incrementAndGet();return true;});
        var failure=new NeutralEnrichmentTransactions.Unavailable(NeutralEnrichmentTransactions.Unavailable.Kind.CONNECTION,"08001",null);
        assertThat(tx.read(()->{if(calls.incrementAndGet()==1)throw failure;return 7;})).isEqualTo(7);
        assertThat(calls).hasValue(2);assertThat(authority).hasValue(1);verify(worker).retryableBeforeReservation(job);
        assertThatThrownBy(()->tx.read(()->{calls.incrementAndGet();throw failure;})).isSameAs(failure);
        assertThat(calls).hasValue(3);
    }
    @Test void cannotReplayAfterAnyDurableProgressOrLostOwnershipOrRevokedAuthority(){
        for(boolean clean:new boolean[]{false,true}){
            var worker=mock(SharedEnrichmentWorkerStore.class);var job=mock(SharedEnrichmentStore.Job.class);
            when(job.id()).thenReturn(UUID.randomUUID());when(worker.retryableBeforeReservation(job)).thenReturn(clean);
            var calls=new AtomicInteger();var failure=new NeutralEnrichmentTransactions.Unavailable(NeutralEnrichmentTransactions.Unavailable.Kind.LOCK,"55P03",null);
            var tx=new PreReservationDatabaseRetry(direct,worker,job,System.nanoTime()+5_000_000_000L,SharedEnrichmentTelemetry.noop(),()->false);
            assertThatThrownBy(()->tx.write(()->{calls.incrementAndGet();throw failure;})).isSameAs(failure);
            assertThat(calls).hasValue(1);
        }
    }
    @Test void unknownDatabaseAndPolicyFailuresNeverRetry(){
        for(var kind:List.of(NeutralEnrichmentTransactions.Unavailable.Kind.DATABASE,NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT)){
            var worker=mock(SharedEnrichmentWorkerStore.class);var job=mock(SharedEnrichmentStore.Job.class);
            when(job.id()).thenReturn(UUID.randomUUID());var calls=new AtomicInteger();
            var failure=new NeutralEnrichmentTransactions.Unavailable(kind,null,null);
            var tx=new PreReservationDatabaseRetry(direct,worker,job,System.nanoTime()+5_000_000_000L,SharedEnrichmentTelemetry.noop(),()->true);
            assertThatThrownBy(()->tx.read(()->{calls.incrementAndGet();throw failure;})).isSameAs(failure);
            assertThat(calls).hasValue(1);verifyNoInteractions(worker);
        }
    }
}
