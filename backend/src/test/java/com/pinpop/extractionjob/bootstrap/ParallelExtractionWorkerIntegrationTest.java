package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import com.sun.net.httpserver.HttpServer;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extraction.application.port.out.*;
import com.pinpop.extraction.infrastructure.apify.*;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.worker.consumer.RabbitExtractionJobListener;
import com.pinpop.extractionjob.worker.messaging.*;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservationPort;
import com.pinpop.providerconcurrency.application.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerEndpoint;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.ObjectMapper;

/** Bounded composition: real Worker/store/budget/capacity/local gate/Rabbit/Apify HTTP.
 * Gemini/Kakao outcome projection is synthetic; quality/proof are covered by their existing suites. */
class ParallelExtractionWorkerIntegrationTest {
    static final ParallelExtractionDatabaseFixture db=new ParallelExtractionDatabaseFixture();
    static final RabbitMQContainer rabbit=new RabbitMQContainer("rabbitmq:4.1.4-management");
    @BeforeAll static void start() throws Exception { db.start(); rabbit.start(); }
    @AfterAll static void stop() { try { rabbit.stop(); } finally { db.close(); } }
    @ParameterizedTest @CsvSource({"1,1,NONE","1,2,NONE","1,3,NONE","1,4,NONE","2,1,NONE","2,2,NONE","2,3,NONE","2,4,NONE","3,1,NONE","3,2,NONE","3,3,NONE","3,4,NONE","4,1,NONE","4,2,NONE","4,3,NONE","4,4,NONE","4,3,BEFORE_RECEIVE","4,3,BEFORE_ACK"})
    void actualConsumerAndApifyOverlapAreBoundedAcrossAcquisitionAndCleanup(int n,int cap,DuplicateGap duplicateGap) throws Exception {
        db.reset(cap);
        try(var server=new Server(Math.min(n,cap)); var context=db.capacityContext(cap);
                var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,
                        ProviderConcurrencyObservationPort.noOp(),cap)) {
            // Observe between completed HTTP exchanges, not while a 7s CREATE/3s DELETE is in flight.
            // The real 50s acquisition/20s cleanup budgets and independent fault cases remain intact.
            server.observeBetweenHttpCalls = true;
            SharedRunCapacity capacity=context.getBean(SharedRunCapacity.class);
            var connections=connections(n); var publishers=connections(4); var control=connections(8); var guard=new DrainingWorkerRunAdmission(n);
            org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer container=null;
            var deliveryObserver=new AtomicReference<DeliveryObserver>();
            try {
                declare(control);
                var accepted=new ArrayList<ExtractionJobStore.Accepted>();
                var admission=db.store(true,6);
                for(int i=0;i<n+1;i++) accepted.add((ExtractionJobStore.Accepted)admission.admit(
                        ExtractionBacklogIntegrationTest.command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/")));
                deliveryObserver.set(new DeliveryObserver(accepted.stream().map(job -> job.job().jobId()).collect(java.util.stream.Collectors.toSet())));
                var worker=new ExtractionJobWorkerService(db.workerStore(), preparation(server,capacity,coordinator),
                        Clock.systemUTC(),capacity).withRunAdmission(guard);
                var listener=new RabbitExtractionJobListener(new ExtractionJobMessageCodec(),worker);
                var env=new MockEnvironment().withProperty("pinpop.extraction-jobs.consumers",""+n)
                        .withProperty("pinpop.apify-capacity.enabled","true");
                var endpoint=new SimpleRabbitListenerEndpoint(); endpoint.setId("w3-matrix"); endpoint.setQueueNames(RabbitExtractionJobListener.QUEUE);
                endpoint.setMessageListener((org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener)(message,channel) ->
                        deliveryObserver.get().receive(message,channel,listener));
                container=new ExtractionJobWorkerBootstrapConfiguration().parallelExtractionJobListenerContainerFactory(connections,env,guard).createListenerContainer(endpoint);
                container.afterPropertiesSet(); container.start();
                var publisher=new ExtractionJobRabbitPublisher(publishers,new ExtractionJobMessageCodec());
                for(var job:accepted) assertThat(publisher.publish(job.job().jobId())).isTrue();
                assertThat(server.arrived.await(8,TimeUnit.SECONDS)).isTrue();
                assertThat(server.creates).hasValue(Math.min(n,cap)); assertThat(db.occupied()).isEqualTo(Math.min(n,cap));
                assertThat(guard.activeCount()).isLessThanOrEqualTo(n);
                // Production connection semaphore and actual consumer inventory bound deliveries.
                assertThat(container.getActiveConsumerCount()).isEqualTo(n);
                await(() -> guard.activeCount()==n);
                awaitQueueCounts(1,n);
                assertThat(connections.getChannelCacheSize()).isEqualTo(n);
                db.noHeldNetworkConnection();
                for(var job:accepted) { assertThat(admission.find(job.job().ownerId(),job.job().jobId())).isPresent();
                    assertThat(admission.find(UUID.randomUUID(),job.job().jobId())).isEmpty(); }
                server.releaseAcquisition.countDown();
                assertThat(server.cleanupArrived.await(8,TimeUnit.SECONDS)).isTrue();
                assertThat(db.occupied()).isEqualTo(Math.min(n,cap));
                assertThat(server.creates).hasValue(Math.min(n,cap)); db.noHeldNetworkConnection();
                server.releaseCleanup.countDown();
                await(() -> db.admin.sql("select count(*) from pinpop.extraction_jobs where status in ('QUEUED','PROCESSING')").query(Integer.class).single()==0);
                await(() -> guard.activeCount()==0);
                assertThat(server.boundaryFailure.get()).as("matrix observation gates must never time out, even if cleanup retries succeed").isNull();
                assertThat(server.creates).hasValue(n+1); assertThat(server.maximum.get()).isEqualTo(Math.min(n,cap));
                assertThat(server.deletes).hasValue((n+1)*4); assertThat(db.occupied()).isZero();
                assertThat(db.admin.sql("select count(*) from pinpop.extraction_jobs where status='NO_CANDIDATE'").query(Integer.class).single()).isEqualTo(n+1);
                // ready=0/local runs=0 do not imply delivery/manual ACK completion.
                deliveryObserver.get().awaitInitial(); awaitQueueCounts(0,0);
                // Durable duplicate delivery cannot reserve another V12 budget or POST.
                int reserved=db.admin.sql("select coalesce(sum(apify_used),0) from pinpop.paid_extraction_budget_windows").query(Integer.class).single();
                var duplicate=deliveryObserver.get().armDuplicate(accepted.getFirst().job().jobId(),duplicateGap);
                assertThat(publisher.publish(accepted.getFirst().job().jobId())).isTrue();
                if(duplicateGap!=DuplicateGap.NONE) {
                    assertThat(duplicate.held.await(10,TimeUnit.SECONDS)).as("actual duplicate reached controlled boundary").isTrue();
                    awaitQueueCounts(0,1); duplicate.assertPending();
                    if(duplicateGap==DuplicateGap.BEFORE_ACK) assertThat(guard.activeCount()).isZero();
                    duplicate.release.countDown();
                }
                deliveryObserver.get().awaitDuplicate(); awaitQueueCounts(0,0);
                if(n%2==0) {
                    var stopped=new CountDownLatch(1); container.stop(stopped::countDown);
                    assertThat(stopped.await(15,TimeUnit.SECONDS)).as("async shutdown callback; active consumers=%s, local runs=%s", container.getActiveConsumerCount(), guard.activeCount()).isTrue();
                } else container.stop();
                // Stop completion includes the actual listener return/manual ACK boundary.
                assertThat(guard.register()).isNull(); assertThat(guard.activeCount()).isZero();
                assertThat(server.creates).hasValue(n+1); assertThat(containerReady(control)).isZero();
                assertThat(db.admin.sql("select coalesce(sum(apify_used),0) from pinpop.paid_extraction_budget_windows").query(Integer.class).single()).isEqualTo(reserved);
                if(n==2 && cap==2) {
                    // Restart creates a fresh completion generation only after the real
                    // previous Spring callback/ACK and guard drain have completed.
                    deliveryObserver.set(new DeliveryObserver(Set.of()));
                    deliveryObserver.get().armDuplicate(accepted.getFirst().job().jobId(),DuplicateGap.NONE);
                    container.start();
                    try(var run=guard.register()) { assertThat(run).isNotNull(); assertThat(run.enterClaim()).isTrue(); }
                    assertThat(publisher.publish(accepted.getFirst().job().jobId())).isTrue();
                    deliveryObserver.get().awaitDuplicate(); awaitQueueCounts(0,0);
                    var restartedStopped=new CountDownLatch(1); container.stop(restartedStopped::countDown);
                    assertThat(restartedStopped.await(8,TimeUnit.SECONDS)).isTrue();
                    assertThat(server.creates).hasValue(n+1); assertThat(guard.activeCount()).isZero();
                    assertThat(containerReady(control)).isZero(); awaitQueueCounts(0,0);
                }
                db.assertSourceHistory();
            } finally {
                if(deliveryObserver.get()!=null) deliveryObserver.get().release();
                server.releaseAcquisition.countDown(); server.releaseCleanup.countDown();
                if(container!=null) { container.stop(); container.destroy(); }
                connections.destroy(); publishers.destroy(); control.destroy();
            }
        }
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.EnumSource(value=Fault.class,names={"RATE_LIMIT","SERVER_ERROR","LOST_REPLY","HEADER_TIMEOUT","BODY_TIMEOUT","CANCEL_HEADER","CANCEL_BODY","CLEANUP_ERROR"})
    void twoConsumersRemainBoundedAndQueryableThroughRealHttpFaults(Fault fault) throws Exception {
        db.reset(2);
        try(var server=new Server(2,fault); var capacityContext=db.capacityContext(2);
                var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ProviderConcurrencyObservationPort.noOp(),2)) {
            var capacity=capacityContext.getBean(SharedRunCapacity.class);
            var consumer=connections(2); var publisher=connections(4); var control=connections(8);
            var guard=new DrainingWorkerRunAdmission(2);
            org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer container=null;
            try {
                declare(control);
                var store=db.store(true,6); var jobs=new ArrayList<ExtractionJobStore.Accepted>();
                for(int i=0;i<3;i++) jobs.add((ExtractionJobStore.Accepted)store.admit(ExtractionBacklogIntegrationTest.command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/")));
                var worker=new ExtractionJobWorkerService(db.workerStore(),preparation(server,capacity,coordinator),Clock.systemUTC(),capacity).withRunAdmission(guard);
                container=listenerContainer(consumer,guard,worker,"fault",2); container.start();
                var messages=new ExtractionJobRabbitPublisher(publisher,new ExtractionJobMessageCodec());
                for(var job:jobs) assertThat(messages.publish(job.job().jobId())).isTrue();
                assertThat(server.arrived.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(server.creates).hasValue(2); assertThat(db.occupied()).isEqualTo(2);
                assertThat(guard.activeCount()).isEqualTo(2); assertThat(container.getActiveConsumerCount()).isEqualTo(2);
                // Quorum statistics may lag. The actual two callbacks and prefetch1 bound
                // in-flight deliveries; stable ready/unacked are checked by the 16-case matrix.
                assertThat(containerReady(control)).isBetween(0,1); db.noHeldNetworkConnection();
                for(var job:jobs) { assertThat(store.find(job.job().ownerId(),job.job().jobId())).isPresent(); assertThat(store.find(UUID.randomUUID(),job.job().jobId())).isEmpty(); }
                if(fault.name().startsWith("CANCEL")) { var epoch=guard.freeze(); guard.shutdownComplete(epoch); }
                else if(!fault.name().contains("TIMEOUT")) server.releaseAcquisition.countDown();
                server.releaseCleanup.countDown();
                await(() -> db.admin.sql("select count(*) from pinpop.extraction_jobs where status='FAILED'").query(Integer.class).single()==2);
                // Ambiguous remote creation/failed cleanup is NOT released by timeout/cancellation.
                assertThat(db.occupied()).isEqualTo(2); assertThat(server.creates).hasValue(2);
                guard.freeze(); server.releaseAcquisition.countDown(); container.stop();
                assertThat(guard.activeCount()).isZero(); db.noHeldNetworkConnection();
                assertThat(store.find(jobs.get(2).job().ownerId(),jobs.get(2).job().jobId()).orElseThrow().status().name()).isEqualTo("QUEUED");
                assertThat(server.deletes.get()).isEqualTo(fault==Fault.CLEANUP_ERROR?16:0);
            } finally {
                guard.freeze(); server.releaseAcquisition.countDown(); server.releaseCleanup.countDown();
                if(container!=null) {container.stop();container.destroy();} consumer.destroy();publisher.destroy();control.destroy();
            }
        }
    }
    static org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer listenerContainer(CachingConnectionFactory connections,DrainingWorkerRunAdmission guard,
            ExtractionJobWorkerService worker,String id,int n) throws Exception {
        var listener=new RabbitExtractionJobListener(new ExtractionJobMessageCodec(),worker);
        var endpoint=new SimpleRabbitListenerEndpoint(); endpoint.setId(id); endpoint.setQueueNames(RabbitExtractionJobListener.QUEUE);
        endpoint.setMessageListener((org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener)listener::receive);
        var env=new MockEnvironment().withProperty("pinpop.extraction-jobs.consumers",""+n).withProperty("pinpop.apify-capacity.enabled","true");
        var container=new ExtractionJobWorkerBootstrapConfiguration().parallelExtractionJobListenerContainerFactory(connections,env,guard).createListenerContainer(endpoint);
        container.afterPropertiesSet(); return container;
    }

    @ParameterizedTest @CsvSource({"0","500"})
    void apiAndTwoWorkerReplicasShareCapAndQueuedWorkersReceiveNextStart(long workerStartGapMillis) throws Exception {
        db.reset(2);
        try(var server=new Server(2,workerStartGapMillis); var capacity1=db.capacityContext(2); var capacity2=db.capacityContext(2);
                var workerGate1=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ProviderConcurrencyObservationPort.noOp(),2);
                var workerGate2=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ProviderConcurrencyObservationPort.noOp(),2);
                var apiGate=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ProviderConcurrencyObservationPort.noOp());
                // Owned platform API callers make the actual WAIT stack observation stable;
                // production Worker/provider executors and transport remain unchanged.
                var pool=Executors.newFixedThreadPool(2)) {
            server.firstApi=true;
            var capacity=capacity1.getBean(SharedRunCapacity.class); var second=capacity2.getBean(SharedRunCapacity.class);
            var firstApi=pool.submit(()->acquireApi(server,capacity,apiGate));
            await(() -> server.apiStarts.get()==1 && server.creates.get()==1);
            var consumer1=connections(2); var consumer2=connections(2); var publisher=connections(4); var control=connections(8);
            var guard1=new DrainingWorkerRunAdmission(2); var guard2=new DrainingWorkerRunAdmission(2);
            org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer listener1=null,listener2=null;
            try {
                declare(control);
                var store=db.store(true,6); var jobs=new ArrayList<ExtractionJobStore.Accepted>();
                for(int i=0;i<4;i++) jobs.add((ExtractionJobStore.Accepted)store.admit(ExtractionBacklogIntegrationTest.command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/")));
                listener1=listenerContainer(consumer1,guard1,new ExtractionJobWorkerService(db.workerStore(),preparation(server,capacity,workerGate1),Clock.systemUTC(),capacity).withRunAdmission(guard1),"replica1",2);
                listener2=listenerContainer(consumer2,guard2,new ExtractionJobWorkerService(db.workerStore(),preparation(server,second,workerGate2),Clock.systemUTC(),second).withRunAdmission(guard2),"replica2",2);
                listener1.start(); listener2.start();
                var messages=new ExtractionJobRabbitPublisher(publisher,new ExtractionJobMessageCodec());
                for(var job:jobs) assertThat(messages.publish(job.job().jobId())).isTrue();
                assertThat(server.arrived.await(5,TimeUnit.SECONDS)).isTrue();
                await(() -> db.admin.sql("select count(*) from pinpop.apify_run_start_demands").query(Integer.class).single()==3);
                assertThat(guard1.activeCount()).isEqualTo(2); assertThat(guard2.activeCount()).isEqualTo(2);
                assertThat(db.occupied()).isEqualTo(2); db.noHeldNetworkConnection();
                for(var job:jobs) assertThat(store.find(job.job().ownerId(),job.job().jobId())).isPresent();
                var waitingThread=new AtomicReference<Thread>();
                var waitingApi=pool.submit(()-> { waitingThread.set(Thread.currentThread()); acquireApi(server,capacity,apiGate); });
                long apiWaitBound=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                boolean observedWait=false;
                while(System.nanoTime()<apiWaitBound && !observedWait) {
                    if(waitingApi.isDone()) waitingApi.get();
                    var thread=waitingThread.get();
                    if(thread!=null) {
                        var stack=thread.getStackTrace();
                        observedWait=Arrays.stream(stack).anyMatch(frame -> frame.getClassName().equals("java.lang.Thread") && frame.getMethodName().startsWith("sleep"))
                                && Arrays.stream(stack).anyMatch(frame -> frame.getClassName().equals("com.pinpop.apifycapacity.application.service.SharedRunCapacityService")
                                        && frame.getMethodName().equals("await"));
                    }
                    if(!observedWait) Thread.sleep(10);
                }
                assertThat(observedWait).as("actual API capacity poll WAIT observed: %s", waitingThread.get()==null ? "no caller" : Arrays.toString(waitingThread.get().getStackTrace())).isTrue();
                // The observed sleep is AFTER a real durable reserve returned WAIT, not
                // merely executor submission; no source implementation is substituted.
                // Only the existing API run is released; queued Worker demand gets its slot
                // while the second API contender is already waiting in a different request.
                server.releaseFirstApi.countDown(); firstApi.get(8,TimeUnit.SECONDS);
                await(() -> server.workerStarts.get()==2 && server.creates.get()==3);
                if(workerStartGapMillis>0) assertThat(server.workerGapObserved).as("second Worker permit observed before its HTTP arrival").isTrue();
                assertThat(server.apiStarts).hasValue(1); assertThat(server.creates).hasValue(3);
                assertThat(waitingApi.isDone()).isFalse(); assertThat(db.occupied()).isEqualTo(2);
                server.releaseAcquisition.countDown(); server.releaseCleanup.countDown();
                await(() -> db.admin.sql("select count(*) from pinpop.extraction_jobs where status in ('QUEUED','PROCESSING')").query(Integer.class).single()==0);
                waitingApi.get(8,TimeUnit.SECONDS);
                assertThat(server.creates).hasValue(6); assertThat(server.workerStarts).hasValue(4); assertThat(server.apiStarts).hasValue(2);
                assertThat(server.maximum.get()).isEqualTo(2); assertThat(db.occupied()).isZero();
            } finally {
                server.releaseFirstApi.countDown();server.releaseAcquisition.countDown();server.releaseCleanup.countDown();
                if(listener1!=null){listener1.stop();listener1.destroy();} if(listener2!=null){listener2.stop();listener2.destroy();}
                consumer1.destroy();consumer2.destroy();publisher.destroy();control.destroy();
            }
        }
    }
    static void acquireApi(Server server,SharedRunCapacity capacity,BoundedProviderConcurrencyCoordinator coordinator) {
        var deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(120);
        var result=(AdmissionResult.Granted)coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PREVIEW,deadline,()->false));
        try(var lease=result.lease()) {
            var stage=(StageAdmissionResult.Granted)coordinator.acquireStage(new StageAdmissionCommand(lease,ProviderStage.APIFY,deadline,()->false));
            try(var held=stage.lease()) { acquire(server,capacity,false,UUID.randomUUID().toString()); }
        }
    }

    @Test void actualContextCloseDrainsClaimedHttpCleanupAndAckBeforeCoordinatorDestruction() throws Exception {
        db.reset(2);
        try(var server=new Server(1); var capacityContext=db.capacityContext(2)) {
            var capacity=capacityContext.getBean(SharedRunCapacity.class);
            var consumer=connections(2); var publisher=connections(4); var control=connections(8);
            var registry=new org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry();
            var context=productionContext(registry);
            var guard=new DrainingWorkerRunAdmission(2);
            var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ProviderConcurrencyObservationPort.noOp(),2);
            var destroyed=new AtomicBoolean();
            var env=new MockEnvironment().withProperty("pinpop.extraction-jobs.consumers","2").withProperty("pinpop.apify-capacity.enabled","true");
            var worker=new ExtractionJobWorkerService(db.workerStore(),preparation(server,capacity,coordinator),Clock.systemUTC(),capacity).withRunAdmission(guard);
            var listener=new RabbitExtractionJobListener(new ExtractionJobMessageCodec(),worker);
            var endpoint=new SimpleRabbitListenerEndpoint(); endpoint.setId("pinpopExtractionJobConsumer"); endpoint.setQueueNames(RabbitExtractionJobListener.QUEUE);
            endpoint.setMessageListener((org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener)listener::receive);
            var productionStopRegistered=new CountDownLatch(1);
            var factory=org.mockito.Mockito.spy(new ExtractionJobWorkerBootstrapConfiguration()
                    .parallelExtractionJobListenerContainerFactory(consumer,env,guard));
            org.mockito.Mockito.doAnswer(creation-> {
                var actual=(org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer)creation.callRealMethod();
                var observed=org.mockito.Mockito.spy(actual);
                org.mockito.Mockito.doAnswer(stop-> {
                    stop.callRealMethod();
                    if(Thread.currentThread().getName().equals("pinpop-worker-drain-pinpopExtractionJobConsumer"))
                        productionStopRegistered.countDown();
                    return null;
                }).when(observed).stop(org.mockito.Mockito.any(Runnable.class));
                return observed;
            }).when(factory).createListenerContainer(org.mockito.Mockito.any(org.springframework.amqp.rabbit.listener.RabbitListenerEndpoint.class));
            registry.registerListenerContainer(endpoint,factory,false);
            var container=(org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer)registry.getListenerContainer("pinpopExtractionJobConsumer");
            try(var pool=Executors.newSingleThreadExecutor()) {
                declare(control);
                context.registerBean("providerDestroyBoundary",org.springframework.beans.factory.DisposableBean.class,()->()-> {
                    assertThat(guard.activeCount()).isZero(); assertThat(db.occupied()).isZero();
                    assertThat(server.deletes).hasValue(4); assertThat(server.active).hasValue(0);
                    assertThat(containerReady(control)).isZero();
                    assertThat(db.admin.sql("select count(*) from pinpop.extraction_jobs where status='NO_CANDIDATE'").query(Integer.class).single()).isOne();
                    // Real resources belong to the context's destruction boundary.
                    coordinator.close(); capacityContext.close();
                    consumer.destroy(); publisher.destroy(); control.destroy(); destroyed.set(true);
                });
                context.refresh();
                var job=(ExtractionJobStore.Accepted)db.store(true,6).admit(ExtractionBacklogIntegrationTest.command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"));
                assertThat(new ExtractionJobRabbitPublisher(publisher,new ExtractionJobMessageCodec()).publish(job.job().jobId())).isTrue();
                assertThat(server.arrived.await(5,TimeUnit.SECONDS)).isTrue();
                // An earlier async stop already made Spring inactive. The real
                // production coordinator repeats stop while its normal 110s budget remains.
                var firstStopped=new CountDownLatch(1);
                container.stop(firstStopped::countDown);
                await(() -> !container.isRunning());
                assertThat(firstStopped.getCount()).isOne();
                var closing=pool.submit(context::close);
                var repeatedStopped=new CountDownLatch(1);
                container.stop(repeatedStopped::countDown);
                assertThat(repeatedStopped.getCount()).isOne();
                // Observe the real coordinator's stop(callback) callRealMethod return,
                // not an estimated dependent count or health already DOWN from stop #1.
                assertThat(productionStopRegistered.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat((long)org.springframework.test.util.ReflectionTestUtils.getField(container,"shutdownTimeout")).isBetween(1L,110_000L);
                var health=(org.springframework.boot.health.contributor.HealthIndicator)context.getBean("productionWorkerHealthIndicator");
                assertThat(health.health().getStatus()).isEqualTo(org.springframework.boot.health.contributor.Status.DOWN);
                assertThat(guard.register()).isNull(); assertThat(closing.isDone()).isFalse(); assertThat(destroyed).isFalse();
                server.releaseAcquisition.countDown(); assertThat(server.cleanupArrived.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(closing.isDone()).isFalse(); assertThat(db.occupied()).isOne(); db.noHeldNetworkConnection();
                assertThat(firstStopped.getCount()).isOne(); assertThat(repeatedStopped.getCount()).isOne();
                server.releaseCleanup.countDown(); closing.get(8,TimeUnit.SECONDS);
                assertThat(destroyed).isTrue();
                assertThat(firstStopped.await(1,TimeUnit.SECONDS)).isTrue();
                assertThat(repeatedStopped.await(1,TimeUnit.SECONDS)).isTrue();
                assertThat(db.store(true,6).find(job.job().ownerId(),job.job().jobId()).orElseThrow().status().name()).isEqualTo("NO_CANDIDATE");
            } finally {
                server.releaseAcquisition.countDown(); server.releaseCleanup.countDown(); context.close(); container.destroy();
                coordinator.close(); consumer.destroy(); publisher.destroy(); control.destroy();
            }
        }
    }

    static org.springframework.context.annotation.AnnotationConfigApplicationContext productionContext(
            org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry registry) {
        var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("worker");
        context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("w3-consumer",
                Map.of("pinpop.extraction-jobs.enabled","true","pinpop.extraction-jobs.worker-enabled","true","pinpop.paid-extraction.enabled","true")));
        context.register(com.pinpop.opsobservability.bootstrap.ProductionWorkerShutdownConfiguration.class);
        context.registerBean("rabbitListenerEndpointRegistry",org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry.class,()->registry);
        context.registerBean("extractionJobMaintenanceScheduler",ScheduledThreadPoolExecutor.class,()->new ScheduledThreadPoolExecutor(1),
                definition->definition.setDestroyMethodName("shutdown"));
        return context;
    }

    @Test void actualProductionDeadlinePreservesUnknownPermitAndNeverStartsAnotherPost() throws Exception {
        db.reset(1);
        try(var server=new Server(1); var capacityContext=db.capacityContext(1);
                var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ProviderConcurrencyObservationPort.noOp(),1)) {
            var capacity=capacityContext.getBean(SharedRunCapacity.class);
            var consumer=connections(1); var publisher=connections(4); var control=connections(8);
            var registry=new org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry();
            var context=productionContext(registry);
            var guardTime=new AtomicLong(10);
            var guard=new DrainingWorkerRunAdmission(1,guardTime::get);
            var worker=new ExtractionJobWorkerService(db.workerStore(),preparation(server,capacity,coordinator),Clock.systemUTC(),capacity).withRunAdmission(guard);
            var listener=new RabbitExtractionJobListener(new ExtractionJobMessageCodec(),worker);
            var endpoint=new SimpleRabbitListenerEndpoint(); endpoint.setId("pinpopExtractionJobConsumer"); endpoint.setQueueNames(RabbitExtractionJobListener.QUEUE);
            endpoint.setMessageListener((org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener)listener::receive);
            registry.registerListenerContainer(endpoint,new ExtractionJobWorkerBootstrapConfiguration().parallelExtractionJobListenerContainerFactory(
                    consumer,new MockEnvironment().withProperty("pinpop.extraction-jobs.consumers","1").withProperty("pinpop.apify-capacity.enabled","true"),guard),false);
            var container=(org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer)registry.getListenerContainer("pinpopExtractionJobConsumer");
            try {
                declare(control); context.refresh();
                var store=db.store(true,6);
                var job=(ExtractionJobStore.Accepted)store.admit(ExtractionBacklogIntegrationTest.command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"));
                var queued=(ExtractionJobStore.Accepted)store.admit(ExtractionBacklogIntegrationTest.command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"));
                var messages=new ExtractionJobRabbitPublisher(publisher,new ExtractionJobMessageCodec());
                assertThat(messages.publish(job.job().jobId())).isTrue();
                assertThat(server.arrived.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(messages.publish(queued.job().jobId())).isTrue();
                // First real async stop is already inactive when the production
                // coordinator supplies a shorter timeout and repeats stop(callback).
                var firstStopped=new CountDownLatch(1);
                var shutdownMonitor=org.springframework.test.util.ReflectionTestUtils.getField(container,"shutdownMonitor");
                record CallbackCompletion(Object identity,boolean springCompleted,boolean invocationReturned,
                        boolean futureDone,boolean exceptional) {}
                var callbackCompletion=new AtomicReference<CallbackCompletion>();
                var invalidCallback=new AtomicBoolean();
                container.stop(() -> {
                    try {
                        synchronized(shutdownMonitor) {
                            var original=org.springframework.test.util.ReflectionTestUtils.getField(container,"shutdown");
                            var completed=(CompletableFuture<?>)org.springframework.test.util.ReflectionTestUtils.getField(original,"completed");
                            var observed=new CallbackCompletion(original,
                                    Boolean.TRUE.equals(org.springframework.test.util.ReflectionTestUtils.getField(original,"springCompleted")),
                                    Boolean.TRUE.equals(org.springframework.test.util.ReflectionTestUtils.getField(original,"invocationReturned")),
                                    completed.isDone(),completed.isCompletedExceptionally());
                            callbackCompletion.set(observed);
                            if (!observed.springCompleted() || !observed.invocationReturned()
                                    || !observed.futureDone() || observed.exceptional()) invalidCallback.set(true);
                        }
                    } catch (RuntimeException | Error observationFailure) {
                        invalidCallback.set(true);
                    } finally { firstStopped.countDown(); }
                });
                final Object originalShutdown;
                synchronized(shutdownMonitor) {
                    originalShutdown=org.springframework.test.util.ReflectionTestUtils.getField(container,"shutdown");
                }
                assertThat(originalShutdown).isNotNull();
                Runnable assertOriginalCompletion=() -> {
                    synchronized(shutdownMonitor) {
                        assertThat(org.springframework.test.util.ReflectionTestUtils.getField(container,"shutdown")).isSameAs(originalShutdown);
                        var completed=(CompletableFuture<?>)org.springframework.test.util.ReflectionTestUtils.getField(originalShutdown,"completed");
                        // A pending callback can coexist with normal completion, but
                        // exceptional completion must fail even when thenRun never runs.
                        assertThat(completed.isCompletedExceptionally()).isFalse();
                        assertThat(invalidCallback).isFalse();
                        var observed=callbackCompletion.get();
                        if (observed!=null) assertThat(observed.identity()).isSameAs(originalShutdown);
                        if (firstStopped.getCount()==0) assertThat(observed).isNotNull();
                    }
                };
                await(() -> !container.isRunning());
                assertThat(guard.activeCount()).isOne(); assertThat(firstStopped.getCount()).isOne();
                var stopping=(DrainingWorkerRunAdmission.Epoch)org.springframework.test.util.ReflectionTestUtils.getField(guard,"epoch");
                long firstDeadline=stopping.deadline;
                guardTime.addAndGet(TimeUnit.SECONDS.toNanos(109));
                var shutdown=context.getBean("productionWorkerHealthIndicator");
                assertThat((long)org.springframework.test.util.ReflectionTestUtils.getField(shutdown,"budgetNanos")).isEqualTo(TimeUnit.SECONDS.toNanos(110));
                // Test-only monotonic jump accelerates the real coordinator's single
                // 110s deadline; its production budget, container, registry and close path are real.
                var reads=new AtomicInteger();
                org.springframework.test.util.ReflectionTestUtils.setField(shutdown,"nanos",(java.util.function.LongSupplier)
                        ()->reads.getAndIncrement()==0 ? 0 : TimeUnit.SECONDS.toNanos(110));
                var closing=CompletableFuture.runAsync(context::close);
                await(() -> (long)org.springframework.test.util.ReflectionTestUtils.getField(container,"shutdownTimeout")==1L);
                assertThat((long)org.springframework.test.util.ReflectionTestUtils.getField(container,"shutdownTimeout")).isEqualTo(1L);
                assertThat(stopping.deadline).isEqualTo(guardTime.get()+TimeUnit.MILLISECONDS.toNanos(1));
                assertThat(stopping.deadline).isLessThan(firstDeadline);
                guardTime.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
                closing.get(8,TimeUnit.SECONDS);
                assertOriginalCompletion.run();
                assertThat(guard.register()).isNull();
                await(() -> store.find(job.job().ownerId(),job.job().jobId()).orElseThrow().status().name().equals("FAILED"));
                await(() -> guard.activeCount()==0);
                assertThat(store.find(job.job().ownerId(),job.job().jobId()).orElseThrow().failureCode().name()).isEqualTo("PROCESSING_OUTCOME_UNKNOWN");
                assertThat(store.find(queued.job().ownerId(),queued.job().jobId()).orElseThrow().status().name()).isEqualTo("QUEUED");
                assertThat(server.creates).hasValue(1); assertThat(server.deletes).hasValue(0); assertThat(db.occupied()).isOne();
                assertThat(db.admin.sql("select coalesce(sum(apify_used),0) from pinpop.paid_extraction_budget_windows").query(Integer.class).single()).isOne();
                db.noHeldNetworkConnection();
                assertOriginalCompletion.run();
            } finally {
                server.releaseAcquisition.countDown(); server.releaseCleanup.countDown(); context.close(); container.destroy();
                consumer.destroy(); publisher.destroy(); control.destroy();
            }
        }
    }

    @Test void actualChildCrashAndRestartPreserveUnknownAndNeverDuplicatePost() throws Exception {
        db.reset(1);
        try(var server=new Server(1)) {
            var job=(ExtractionJobStore.Accepted)db.store(true,6).admit(ExtractionBacklogIntegrationTest.command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"));
            Process child=null,restarted=null;
            try {
                child=child(server,job.job().jobId());
                assertThat(server.arrived.await(8,TimeUnit.SECONDS)).isTrue();
                assertThat(db.occupied()).isOne();
                child.destroyForcibly(); assertThat(child.waitFor(5,TimeUnit.SECONDS)).isTrue(); assertThat(child.exitValue()).isNotZero();
                assertThat(server.creates).hasValue(1); assertThat(db.occupied()).isOne();
                // Simulated expired Job lease, NOT 150 seconds of wall-clock crash recovery.
                db.admin.sql("update pinpop.extraction_jobs set lease_until=accepted_at where id=:id")
                        .param("id",job.job().jobId()).update();
                server.releaseAcquisition.countDown(); server.releaseCleanup.countDown();
                restarted=child(server,job.job().jobId());
                assertThat(restarted.waitFor(10,TimeUnit.SECONDS)).isTrue(); assertThat(restarted.exitValue()).isZero();
                assertThat(server.creates).hasValue(1); assertThat(server.deletes).hasValue(0); assertThat(db.occupied()).isOne();
                var result=db.store(true,6).find(job.job().ownerId(),job.job().jobId()).orElseThrow();
                assertThat(result.failureCode().name()).isEqualTo("PROCESSING_OUTCOME_UNKNOWN");
                assertThat(db.admin.sql("select count(*) from pinpop.extraction_jobs where provider_dispatch_started_at is not null").query(Integer.class).single()).isOne();
            } finally {
                server.releaseAcquisition.countDown(); server.releaseCleanup.countDown();
                for(var process:new Process[]{child,restarted}) if(process!=null && process.isAlive()) {
                    process.destroyForcibly(); assertThat(process.waitFor(5,TimeUnit.SECONDS)).isTrue();
                }
            }
        }
    }
    static Process child(Server server,UUID job) throws Exception {
        String classpath=System.getProperty("java.class.path");
        var command=new ArrayList<>(List.of(java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString(),"-Xmx128m","-cp",classpath,
                ParallelExtractionCrashProcess.class.getName(),db.postgres.getJdbcUrl(),server.uri().toString(),job.toString()));
        return new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    static com.pinpop.placeresolution.application.port.in.PrepareAsyncPlaceCandidatesUseCase preparation(Server server,SharedRunCapacity capacity,BoundedProviderConcurrencyCoordinator coordinator) {
        var client=client(server,capacity,true);
        var workflow=new com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow(
                () -> new com.pinpop.extraction.application.service.CaptionAcquisitionPreflight.Ready(
                        new ApifyExecutionContext(new ApifyConfiguration("offline-w3","1.2.3",new java.math.BigDecimal("0.05")))),
                coordinator,new ApifyCaptionAcquisitionAdapter(client),server.providers);
        return command -> {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(120);
            var request=coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PREVIEW,deadline,command.cancellation()::isCancelled));
            if (!(request instanceof AdmissionResult.Granted granted)) throw new IllegalStateException("request rejected");
            try(var lease=granted.lease()) {
                var target=((com.pinpop.extraction.application.port.in.InstagramUrlValidation.Valid)
                        com.pinpop.extraction.application.port.in.InstagramUrlValidation.validate(command.rawUrl())).url();
                var opened=workflow.open(new com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand(
                        command.requestId(),target,Duration.ofSeconds(120),command.cancellation()::isCancelled,lease));
                boolean succeeded=false;
                if(opened instanceof com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult.Open open) {
                    try(var session=open.session()) {
                        succeeded=session.result().acquisition().status()==com.pinpop.extraction.application.port.in.AcquisitionStatus.SUCCEEDED
                                && session.result().cleanup().status()==com.pinpop.extraction.application.port.in.CleanupStatus.SUCCEEDED;
                    }
                }
                return new PreparedAsyncPlaceCandidateResolution(succeeded ? PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE
                        : PreparedAsyncPlaceCandidateResolution.Outcome.EXTRACTION_UNAVAILABLE,false,null,null);
            }
        };
    }
    enum DuplicateGap { NONE, BEFORE_RECEIVE, BEFORE_ACK }

    /** Observes real transport calls; never substitutes an ACK/NACK or use case result. */
    static final class DeliveryObserver {
        final Set<UUID> initialJobs;
        final ConcurrentHashMap<UUID,Delivery> initial=new ConcurrentHashMap<>();
        final AtomicReference<Throwable> failure=new AtomicReference<>();
        final AtomicReference<DuplicateDelivery> duplicate=new AtomicReference<>();
        DeliveryObserver(Set<UUID> initialJobs) { this.initialJobs=Set.copyOf(initialJobs); }
        DuplicateDelivery armDuplicate(UUID job,DuplicateGap gap) {
            var expected=new DuplicateDelivery(job,gap);
            assertThat(duplicate.compareAndSet(null,expected)).as("one duplicate per observer generation").isTrue();
            return expected;
        }
        void receive(org.springframework.amqp.core.Message message,com.rabbitmq.client.Channel channel,
                RabbitExtractionJobListener listener) throws Exception {
            var job=new ExtractionJobMessageCodec().decode(message);
            var delivery=new Delivery(job,channel,message.getMessageProperties().getDeliveryTag());
            var expected=duplicate.get();
            if(expected==null) {
                if(!initialJobs.contains(job) || initial.putIfAbsent(job,delivery)!=null)
                    failure.compareAndSet(null,new AssertionError("unexpected or repeated initial delivery"));
            } else if(!expected.job.equals(job) || !expected.delivery.compareAndSet(null,delivery))
                failure.compareAndSet(null,new AssertionError("unexpected or repeated duplicate delivery"));
            try {
                if(expected!=null && expected.gap==DuplicateGap.BEFORE_RECEIVE) expected.hold();
                var observed=(com.rabbitmq.client.Channel)java.lang.reflect.Proxy.newProxyInstance(
                        com.rabbitmq.client.Channel.class.getClassLoader(),new Class<?>[]{com.rabbitmq.client.Channel.class},
                        (proxy,method,args) -> {
                            String name=method.getName();
                            boolean disposition=name.equals("basicAck") || name.equals("basicNack") || name.equals("basicReject");
                            boolean matching=disposition && args!=null && ((Long)args[0]).longValue()==delivery.tag;
                            if(disposition && (!matching || !name.equals("basicAck") || !Boolean.FALSE.equals(args[1])))
                                failure.compareAndSet(null,new AssertionError("unexpected manual disposition for observed delivery"));
                            if(matching && name.equals("basicAck") && expected!=null && expected.gap==DuplicateGap.BEFORE_ACK) expected.hold();
                            final Object result;
                            try { result=method.invoke(delivery.channel,args); }
                            catch(java.lang.reflect.InvocationTargetException invocation) { throw invocation.getCause(); }
                            if(matching && name.equals("basicAck") && Boolean.FALSE.equals(args[1])) delivery.acked.set(true);
                            return result;
                        });
                listener.receive(message,observed);
                delivery.returned.set(true);
            } catch(Exception | Error unavailable) {
                failure.compareAndSet(null,unavailable);
                throw unavailable;
            }
        }
        void awaitInitial() throws Exception {
            await(() -> {
                assertThat(failure.get()).as("real initial delivery/ACK failure").isNull();
                return initial.keySet().equals(initialJobs) && initial.values().stream().allMatch(Delivery::complete);
            });
            assertThat(initial).hasSize(initialJobs.size());
        }
        void awaitDuplicate() throws Exception {
            await(() -> {
                assertThat(failure.get()).as("real duplicate delivery/ACK failure").isNull();
                var expected=duplicate.get(); var delivery=expected==null?null:expected.delivery.get();
                return delivery!=null && delivery.complete();
            });
        }
        void release() { var expected=duplicate.get(); if(expected!=null) expected.release.countDown(); }
    }
    static final class Delivery {
        final UUID job; final com.rabbitmq.client.Channel channel; final long tag;
        final AtomicBoolean acked=new AtomicBoolean(); final AtomicBoolean returned=new AtomicBoolean();
        Delivery(UUID job,com.rabbitmq.client.Channel channel,long tag) {this.job=job;this.channel=channel;this.tag=tag;}
        boolean complete() { return acked.get() && returned.get(); }
    }
    static final class DuplicateDelivery {
        final UUID job; final DuplicateGap gap; final AtomicReference<Delivery> delivery=new AtomicReference<>();
        final CountDownLatch held=new CountDownLatch(1); final CountDownLatch release=new CountDownLatch(1);
        DuplicateDelivery(UUID job,DuplicateGap gap) {this.job=job;this.gap=gap;}
        void hold() throws InterruptedException {
            held.countDown();
            try { assertThat(release.await(10,TimeUnit.SECONDS)).as("controlled duplicate gate release").isTrue(); }
            catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw interrupted;}
        }
        void assertPending() {
            assertThat(delivery.get()).isNotNull();
            assertThat(delivery.get().job).isEqualTo(job);
            assertThat(delivery.get().acked.get()).as("ready=0 is not ACK completion").isFalse();
            assertThat(delivery.get().returned.get()).as("listener has not returned").isFalse();
        }
    }

    static CachingConnectionFactory connections(int n) {
        var c=new CachingConnectionFactory(rabbit.getHost(),rabbit.getAmqpPort());
        c.setUsername(rabbit.getAdminUsername()); c.setPassword(rabbit.getAdminPassword());
        c.setChannelCacheSize(n); c.setChannelCheckoutTimeout(500);
        c.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED); c.setPublisherReturns(true); c.afterPropertiesSet(); return c;
    }
    static void declare(CachingConnectionFactory c) {
        var admin=new RabbitAdmin(c); admin.deleteQueue(RabbitExtractionJobListener.QUEUE); admin.deleteQueue("pinpop.extraction.jobs.v1.dlq");
        var values=new ExtractionJobWorkerBootstrapConfiguration().extractionJobDeclarables();
        values.getDeclarablesByType(org.springframework.amqp.core.DirectExchange.class).forEach(admin::declareExchange);
        values.getDeclarablesByType(org.springframework.amqp.core.Queue.class).forEach(admin::declareQueue);
        values.getDeclarablesByType(org.springframework.amqp.core.Binding.class).forEach(admin::declareBinding);
    }
    static void awaitQueueCounts(int ready,int unacked) throws Exception {
        // Quorum queue counters refresh asynchronously; do not read a stale zero as the bound.
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        do {
            var queue=rabbit.execInContainer("rabbitmqctl","list_queues","-q","name","messages_ready","messages_unacknowledged");
            assertThat(queue.getExitCode()).isZero();
            var row=queue.getStdout().lines().filter(line->line.startsWith(RabbitExtractionJobListener.QUEUE+"\t")).findFirst().orElseThrow().split("\t");
            if(Integer.parseInt(row[1])==ready && Integer.parseInt(row[2])==unacked) return;
            Thread.sleep(100);
        } while(System.nanoTime()<end);
        throw new AssertionError("bounded ready/unacked counters did not settle");
    }
    static int containerReady(CachingConnectionFactory c) {
        var properties=new RabbitAdmin(c).getQueueProperties(RabbitExtractionJobListener.QUEUE);
        return properties==null?-1:((Number)properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT)).intValue();
    }
    static void await(BooleanSupplier done) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(!done.getAsBoolean() && System.nanoTime()<end) Thread.sleep(20);
        assertThat(done.getAsBoolean()).isTrue();
    }
    static void acquire(Server server, SharedRunCapacity capacity,boolean worker,String id) {
        var result=client(server,capacity,worker).acquire(id,((InstagramUrlValidation.Valid)InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url(),
                new ApifyConfiguration("offline-w3", "1.2.3",new java.math.BigDecimal("0.05")));
        assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
        assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
    }
    static ApifyClient client(Server server,SharedRunCapacity capacity,boolean worker) {
        RemoteRunCapacity bridge=(request,remaining)-> {
            var p=worker?capacity.workerPermit(UUID.fromString(request)):capacity.awaitApi(remaining);
            return new RemoteRunCapacity.Permit() {
                public boolean start(){
                    boolean started=p.start();
                    if(started) {
                        int ordinal=(worker?server.workerStarts:server.apiStarts).incrementAndGet();
                        if(worker && ordinal==2 && server.workerStartGapMillis>0) {
                            server.workerGapObserved.set(server.workerStarts.get()==2 && server.creates.get()==2);
                            try { Thread.sleep(server.workerStartGapMillis); }
                            catch(InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new AssertionError("second Worker permit-to-HTTP gap interrupted",interrupted);
                            }
                        }
                    }
                    return started;
                }
                public void notCreated(){ p.notCreated(); }
                public void finish(boolean confirmed){ p.finish(confirmed); }
                public void close(){ p.close(); }
            };
        };
        var transport=new JdkApifyHttpTransport(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build());
        // Test-only 2s transport deadline accelerates the real JDK headers+body timeout;
        // production acquisition/cleanup deadline constants and retry counts are untouched.
        ApifyHttpTransport bounded=(request,cap)-> {
            if (server.observeBetweenHttpCalls && request.method().equals("DELETE")) {
                if (server.cleanupBoundaryRuns.add(request.uri().getPath().replaceAll(".*?(\\d+)$", "$1")))
                    server.cleanupArrived.countDown();
                server.waitForBoundary(server.releaseCleanup, 10);
            }
            var response = transport.send(server.fault.name().contains("TIMEOUT")
                    ? java.net.http.HttpRequest.newBuilder(request,(name,value)->true).timeout(Duration.ofSeconds(2)).build() : request,cap);
            if (server.observeBetweenHttpCalls && request.method().equals("POST")) {
                server.arrived.countDown();
                server.waitForBoundary(server.releaseAcquisition, 30);
            }
            return response;
        };
        return new ApifyClient(server.uri(),new LoopbackOnlyApifyHttpTransport(bounded),new ObjectMapper(),Clock.systemUTC(),System::nanoTime,ignored->{},bridge);
    }
    enum Fault { NONE, RATE_LIMIT, SERVER_ERROR, LOST_REPLY, HEADER_TIMEOUT, BODY_TIMEOUT, CANCEL_HEADER, CANCEL_BODY, CLEANUP_ERROR }
    static final class Server implements AutoCloseable {
        final HttpServer server; final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
        final ExecutorService providers=Executors.newVirtualThreadPerTaskExecutor();
        final AtomicInteger workerStarts=new AtomicInteger(),apiStarts=new AtomicInteger();
        final Fault fault;
        final long workerStartGapMillis;
        final AtomicBoolean workerGapObserved=new AtomicBoolean();
        final AtomicReference<String> boundaryFailure = new AtomicReference<>();
        final Set<String> cleanupBoundaryRuns = ConcurrentHashMap.newKeySet();
        final Map<String, Set<String>> cleanedTargets = new ConcurrentHashMap<>();
        boolean firstApi;
        boolean observeBetweenHttpCalls;
        final CountDownLatch releaseFirstApi=new CountDownLatch(1);
        final CountDownLatch arrived,cleanupArrived,releaseAcquisition=new CountDownLatch(1),releaseCleanup=new CountDownLatch(1);
        final AtomicInteger creates=new AtomicInteger(),deletes=new AtomicInteger(),active=new AtomicInteger(),maximum=new AtomicInteger();
        Server(int overlap) throws Exception { this(overlap,Fault.NONE); }
        Server(int overlap,long workerStartGapMillis) throws Exception { this(overlap,Fault.NONE,workerStartGapMillis); }
        Server(int overlap,Fault fault) throws Exception { this(overlap,fault,0); }
        Server(int overlap,Fault fault,long workerStartGapMillis) throws Exception {
            this.fault=fault;
            this.workerStartGapMillis=workerStartGapMillis;
            arrived=new CountDownLatch(overlap); cleanupArrived=new CountDownLatch(overlap);
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); server.setExecutor(executor);
            server.createContext("/v2",exchange->{
                String body; int status;
                if(exchange.getRequestMethod().equals("POST")) {
                    int id=creates.incrementAndGet(); maximum.accumulateAndGet(active.incrementAndGet(),Math::max);
                    body=resource("run-succeeded.json").replace("123",""+id);
                    if(fault==Fault.BODY_TIMEOUT || fault==Fault.CANCEL_BODY) {
                        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(201,bytes.length); exchange.getResponseBody().write(bytes,0,1); exchange.getResponseBody().flush();
                        arrived.countDown(); waitFor(releaseAcquisition);
                        try(exchange) { exchange.getResponseBody().write(bytes,1,bytes.length-1); } return;
                    }
                    if (!observeBetweenHttpCalls) {
                        arrived.countDown(); waitFor(firstApi && id==1 ? releaseFirstApi : releaseAcquisition);
                    }
                    if(fault==Fault.LOST_REPLY) { exchange.close(); return; }
                    status=fault==Fault.RATE_LIMIT?429:fault==Fault.SERVER_ERROR?500:201;
                    if(status!=201) body="{}";
                } else if(exchange.getRequestMethod().equals("DELETE")) {
                    int count=deletes.incrementAndGet();
                    if (!observeBetweenHttpCalls) {
                        cleanupArrived.countDown();
                        if(!(firstApi && exchange.getRequestURI().getPath().matches(".*/(?:run|dataset|store|queue)1$"))) waitFor(releaseCleanup);
                    }
                    if (fault != Fault.CLEANUP_ERROR) {
                        String target = exchange.getRequestURI().getPath().replaceAll(".*/", "");
                        String run = target.replaceAll("\\D", "");
                        cleanedTargets.compute(run, (id, targets) -> {
                            if (targets == null) targets = new HashSet<>();
                            if (targets.add(target) && targets.size() == 4) active.decrementAndGet();
                            return targets;
                        });
                    }
                    body=""; status=fault==Fault.CLEANUP_ERROR?500:204;
                } else { body=resource("dataset-feed.json"); status=200; }
                try(exchange) { byte[] bytes=body.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(status,status==204?-1:bytes.length);
                    if(status!=204) exchange.getResponseBody().write(bytes); }
            }); server.start();
        }
        void waitForBoundary(CountDownLatch latch, int seconds) throws java.io.IOException {
            try { waitFor(latch, seconds); }
            catch (java.io.IOException failure) {
                boundaryFailure.compareAndSet(null, failure.getMessage());
                throw failure;
            }
        }
        static void waitFor(CountDownLatch latch) throws java.io.IOException { waitFor(latch, 30); }
        static void waitFor(CountDownLatch latch, int seconds) throws java.io.IOException {
            try { if(!latch.await(seconds,TimeUnit.SECONDS)) throw new java.io.IOException("W3 fixture release missing"); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.IOException("W3 fixture interrupted"); }
        }
        URI uri(){return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/v2");}
        static String resource(String name) throws java.io.IOException {
            try(var in=ParallelExtractionWorkerIntegrationTest.class.getResourceAsStream("/url-preview/apify/"+name)) {return new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        }
        public void close(){ releaseAcquisition.countDown(); releaseCleanup.countDown(); releaseFirstApi.countDown(); providers.close(); server.stop(0); executor.close(); }
    }
}
