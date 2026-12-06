package com.pinpop.extractionocr.infrastructure;

import com.pinpop.extractionocr.application.port.out.CpuImageOcr.Status;
import com.pinpop.extractionocr.application.port.out.OcrProcessCapacity;
import com.pinpop.extractionocr.bootstrap.OcrProcessCapacityBridge;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import com.pinpop.providerconcurrency.application.service.WeightedImageResourceCapacity;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;

class InjectedOcrCapacityLifecycleTest {
    @ParameterizedTest @ValueSource(strings={"TIMEOUT","CANCEL","CLOSE"})
    void injectedGlobalAndLocalLeasesSurviveCancellationUntilActualChildExit(String mode)throws Exception{
        var child=new AtomicReference<Process>();var engine=new AtomicReference<PythonCpuImageOcr>();
        var returned=new AtomicInteger();var premature=new AtomicBoolean();var permitted=new AtomicBoolean(true);
        var waiting=new CountDownLatch(1);
        try(var common=new WeightedImageResourceCapacity(e->{if(e.snapshot().codecWaiters()==1)waiting.countDown();});
            var threads=Executors.newVirtualThreadPerTaskExecutor()){
            var bridge=new OcrProcessCapacityBridge(common);
            OcrProcessCapacity observed=(deadline,allowed)->{
                var held=bridge.acquire(deadline,allowed);
                return new OcrProcessCapacity.Lease(){
                    public void childStarted(){child.set((Process)ReflectionTestUtils.getField(engine.get(),"active"));held.childStarted();}
                    public void close(){premature.compareAndSet(false,child.get()!=null&&child.get().isAlive());returned.incrementAndGet();held.close();}
                };
            };
            try(var adapter=new PythonCpuImageOcr(List.of("/bin/sleep","30"),observed)){
                engine.set(adapter);
                var result=threads.submit(()->adapter.recognize(new byte[8*1024*1024],Instant.now().plusMillis(mode.equals("TIMEOUT")?1000:10000),permitted::get));
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while(child.get()==null&&System.nanoTime()<until)Thread.sleep(5);
                assertThat(child.get()).isNotNull();assertThat(child.get().isAlive()).isTrue();
                assertThat(adapter.recognize(new byte[]{1},Instant.now().plusSeconds(5),()->true).status()).isEqualTo(Status.BUSY);
                var next=threads.submit(()->common.acquire(ImageResourceCapacity.Kind.CODEC,System.nanoTime()+TimeUnit.SECONDS.toNanos(5),()->true));
                assertThat(waiting.await(2,TimeUnit.SECONDS)).isTrue();assertThat(next.isDone()).isFalse();
                if(mode.equals("CANCEL"))permitted.set(false);else if(mode.equals("CLOSE"))adapter.close();
                assertThat(result.get(3,TimeUnit.SECONDS).status()).isEqualTo(mode.equals("TIMEOUT")?Status.TIMED_OUT:Status.CANCELLED);
                try(var acquired=next.get(3,TimeUnit.SECONDS)){
                    assertThat(child.get().isAlive()).isFalse();assertThat(premature).isFalse();assertThat(returned).hasValue(1);
                }
                adapter.close();assertThat(returned).hasValue(1);
            }
        }
    }
}
