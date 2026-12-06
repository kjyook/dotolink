package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import java.util.HashSet;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** Controlled Spring executor isolates completion, failure and generation boundaries. */
class DrainingExtractionListenerContainerTest {
    @Test void repeatedAsyncAndSyncStopsShareCompletionAndCallbackFailureCannotSkipOthers() throws Exception {
        var guard=new DrainingWorkerRunAdmission(1);
        var pending=new AtomicReference<Runnable>();
        var container=activeContainer(guard,pending::set);
        var first=new AtomicInteger(); var later=new AtomicInteger();
        var monitor=ReflectionTestUtils.getField(container,"shutdownMonitor");
        container.stop(first::incrementAndGet);
        container.stop(()-> { assertThat(Thread.holdsLock(monitor)).isFalse(); throw new IllegalStateException("callback fixture"); });
        container.stop(()-> { assertThat(Thread.holdsLock(monitor)).isFalse(); later.incrementAndGet(); });
        assertThat(first).hasValue(0); assertThat(later).hasValue(0);
        assertThatThrownBy(container::start).isInstanceOf(IllegalStateException.class);
        assertThat(guard.register()).isNull();
        try(var pool=Executors.newSingleThreadExecutor()) {
            var entered=new CountDownLatch(1);
            var synchronous=pool.submit(()-> { entered.countDown(); container.stop(); });
            assertThat(entered.await(1,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->synchronous.get(50,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            pending.get().run(); synchronous.get(1,TimeUnit.SECONDS);
        }
        assertThat(first).hasValue(1); assertThat(later).hasValue(1);
        var after=new AtomicInteger(); container.shutdown(after::incrementAndGet);
        assertThat(after).hasValue(1);
        container.destroy();
    }
    @Test void forcedSynchronousWaitDoesNotPublishSuccessfulOriginalDrain() {
        var clock=new AtomicLong(10);
        var guard=new DrainingWorkerRunAdmission(1,clock::get);
        var pending=new AtomicReference<Runnable>();
        var container=activeContainer(guard,pending::set);
        var completed=new AtomicInteger(); container.stop(completed::incrementAndGet);
        container.setShutdownTimeout(1); clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
        container.stop();
        assertThat(completed).hasValue(0);
        assertThatThrownBy(container::start).isInstanceOf(IllegalStateException.class);
        pending.get().run(); assertThat(completed).hasValue(1); container.destroy();
    }
    @Test void startupFailureBeforeDoStartClosesAdmissionAndNeverReportsSuccessfulStop() {
        var guard=new DrainingWorkerRunAdmission(1);
        var container=new DrainingExtractionListenerContainer(guard);
        assertThatThrownBy(container::start).isInstanceOf(RuntimeException.class); // Missing connection factory.
        assertThat(guard.register()).isNull();
        var completed=new AtomicInteger(); container.stop(completed::incrementAndGet);
        assertThat(completed).hasValue(0);
        assertThatThrownBy(container::start).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(container::stop).isInstanceOf(RuntimeException.class);
    }
    @Test void stopDuringStartupFreezesImmediatelyAndFailureCannotBecomeSuccess() throws Exception {
        var guard=new DrainingWorkerRunAdmission(1);
        var container=new DrainingExtractionListenerContainer(guard);
        container.setConnectionFactory(org.mockito.Mockito.mock(org.springframework.amqp.rabbit.connection.ConnectionFactory.class));
        container.setQueueNames("fixture"); container.setMessageListener(message->{});
        var starting=new CountDownLatch(1); var release=new CountDownLatch(1);
        container.setTaskExecutor(command-> {
            starting.countDown();
            try { if(!release.await(2,TimeUnit.SECONDS)) throw new IllegalStateException("startup gate expired"); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
            throw new IllegalStateException("startup executor rejected fixture");
        });
        try(var pool=Executors.newSingleThreadExecutor()) {
            var startup=pool.submit(container::start);
            try {
                assertThat(starting.await(1,TimeUnit.SECONDS)).isTrue();
                var completed=new AtomicInteger(); container.stop(completed::incrementAndGet);
                assertThat(guard.register()).isNull(); assertThat(completed).hasValue(0);
                assertThatThrownBy(container::start).isInstanceOf(IllegalStateException.class);
                release.countDown(); assertThatThrownBy(()->startup.get(2,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
                assertThat(completed).hasValue(0); assertThat(guard.register()).isNull();
            } finally { release.countDown(); }
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"stop","shutdown"})
    void oldSynchronousWrapperMustReturnBeforeRestart(String wrapper) throws Exception {
        var guard=new DrainingWorkerRunAdmission(1);
        var pending=new AtomicReference<Runnable>(); var notRunning=new AtomicInteger();
        var trailing=new CountDownLatch(1); var release=new CountDownLatch(1);
        var container=org.mockito.Mockito.mock(DrainingExtractionListenerContainer.class,
                org.mockito.Mockito.withSettings().useConstructor(guard).defaultAnswer(call-> {
                    String name=call.getMethod().getName(); Object target=call.getMock();
                    if(name.equals("shutdownAndWaitOrCallback")) { pending.set(call.getArgument(0)); return null; }
                    if(name.equals("afterPropertiesSet")) { ReflectionTestUtils.setField(target,"initialized",true); return null; }
                    if(name.equals("doStart")) {
                        ReflectionTestUtils.setField(target,"active",true); ReflectionTestUtils.setField(target,"running",true); return null;
                    }
                    if(name.equals("configureAdminIfNeeded") || name.equals("checkObservation") || name.equals("checkMismatchedQueues")) return null;
                    if(wrapper.equals("stop") && name.equals("setNotRunning") && notRunning.incrementAndGet()==2) {
                        trailing.countDown();
                        if(!release.await(2,TimeUnit.SECONDS)) throw new IllegalStateException("trailing stop gate expired");
                    }
                    Object result=call.callRealMethod();
                    if(wrapper.equals("shutdown") && name.equals("shutdown") && call.getArguments().length==1
                            && call.getArgument(0)==null) {
                        // Public shutdown() still has its initialized=false write ahead.
                        trailing.countDown();
                        if(!release.await(2,TimeUnit.SECONDS)) throw new IllegalStateException("trailing shutdown gate expired");
                    }
                    return result;
                }));
        ReflectionTestUtils.setField(container,"initialized",true);
        ReflectionTestUtils.setField(container,"active",true); ReflectionTestUtils.setField(container,"running",true);
        var first=new AtomicInteger(); container.stop(first::incrementAndGet);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var synchronous=pool.submit(()-> { if(wrapper.equals("stop")) container.stop(); else container.shutdown(); });
            try {
                pending.get().run(); assertThat(trailing.await(1,TimeUnit.SECONDS)).isTrue();
                assertThat(first).hasValue(1);
                assertThatThrownBy(container::start).isInstanceOf(IllegalStateException.class);
                assertThat(guard.register()).isNull();
                release.countDown(); synchronous.get(1,TimeUnit.SECONDS);
                container.start(); assertThat(container.isRunning()).isTrue();
                try(var run=guard.register()) { assertThat(run).isNotNull(); assertThat(run.enterClaim()).isTrue(); }
                var stopped=new AtomicInteger(); container.stop(stopped::incrementAndGet); pending.get().run();
                assertThat(stopped).hasValue(1); assertThat(container.isRunning()).isFalse();
            } finally { release.countDown(); }
        }
    }
    @Test void destroyRejectsRestartFromDrainCallbackAndAfterResourceDestruction() throws Exception {
        var guard=new DrainingWorkerRunAdmission(1); var pending=new AtomicReference<Runnable>();
        var container=activeContainer(guard,pending::set);
        var callbacks=new AtomicInteger();
        container.stop(()-> {
            assertThatThrownBy(container::start).isInstanceOf(IllegalStateException.class);
            callbacks.incrementAndGet();
        });
        try(var pool=Executors.newSingleThreadExecutor()) {
            var destroying=pool.submit(container::destroy);
            Object monitor=ReflectionTestUtils.getField(container,"shutdownMonitor");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);
            while(true) {
                synchronized(monitor) { if(Boolean.TRUE.equals(ReflectionTestUtils.getField(container,"destroyed"))) break; }
                if(System.nanoTime()-deadline>=0) throw new IllegalStateException("destroy reservation not reached");
                Thread.sleep(5);
            }
            assertThat(destroying.isDone()).isFalse(); pending.get().run(); destroying.get(1,TimeUnit.SECONDS);
        }
        assertThat(callbacks).hasValue(1);
        assertThatThrownBy(container::start).isInstanceOf(IllegalStateException.class);
        assertThat(guard.register()).isNull();
    }
    private static DrainingExtractionListenerContainer activeContainer(DrainingWorkerRunAdmission guard,Executor executor) {
        var container=new DrainingExtractionListenerContainer(guard);
        container.setTaskExecutor(executor);
        ReflectionTestUtils.setField(container,"active",true); ReflectionTestUtils.setField(container,"running",true);
        ReflectionTestUtils.setField(container,"consumers",new HashSet<>());
        return container;
    }
}
