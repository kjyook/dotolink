package com.pinpop.runtime.isolation;

import com.pinpop.extractionocr.application.port.out.CpuImageOcr;
import com.pinpop.extractionocr.bootstrap.ExtractionOcrConfiguration;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import com.pinpop.placeimage.bootstrap.worker.PlaceImageWorkerConfiguration;
import com.pinpop.placeimage.bootstrap.worker.PlaceImageWorkerRuntime;
import com.pinpop.placeimage.bootstrap.worker.SharedImageWorkerConfiguration;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.placeimage.infrastructure.codec.ScopedImageLoopbackFixture;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort;
import com.pinpop.providerconcurrency.bootstrap.WorkerResourceBootstrapConfiguration;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Field;
import java.net.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.support.TestPropertySourceUtils;
import tools.jackson.databind.json.JsonMapper;

/** Opt-in, real child/resource fixture. Only synthetic local credentials, isolated DB and loopback provider endpoints. */
public final class SharedEnrichmentStabilityFixture {
    private final Path fixtures = Path.of("/fixtures"), storage = Path.of("/tmp/images");
    private final Measurements measurements = new Measurements();
    private final Map<String, AtomicInteger> gets = new ConcurrentHashMap<>();
    private final Set<UUID> publications = ConcurrentHashMap.newKeySet();
    private final List<Map<String, Object>> cases = new CopyOnWriteArrayList<>();
    private final AtomicInteger unexpected = new AtomicInteger(), latePublications = new AtomicInteger();
    private final AtomicBoolean sampling = new AtomicBoolean(true);
    private final AtomicInteger physicalCodec = new AtomicInteger(), physicalOcr = new AtomicInteger(), physicalOverlap = new AtomicInteger();
    private final List<String> sampleFailures = new CopyOnWriteArrayList<>();
    private HttpServer http;
    private ExecutorService httpExecutor;
    private final Map<String,Object> pipelineSummary=new LinkedHashMap<>();
    private SharedPlaceImageWorkerUseCase shared;
    private volatile ProcessImageCodec privateCodec, sharedCodec;
    private volatile CpuImageOcr ocr;
    private ImageResourceCapacity capacity;

    public static void main(String[] args) throws Exception {
        require(args.length == 0, "no runtime overrides");
        new SharedEnrichmentStabilityFixture().run();
    }

    private void run() throws Exception {
        Files.createDirectories(storage);
        long started = System.nanoTime();
        require(Runtime.getRuntime().maxMemory() <= 512L * 1024 * 1024, "parent heap");
        Path cgroup = Path.of("/sys/fs/cgroup");
        require(Files.readString(cgroup.resolve("memory.max")).trim().equals("2147483648"), "memory limit");
        require(Files.readString(cgroup.resolve("memory.swap.max")).trim().equals("0"), "no swap");
        String[] cpu = Files.readString(cgroup.resolve("cpu.max")).trim().split(" ");
        require(cpu.length == 2 && Long.parseLong(cpu[0]) == Long.parseLong(cpu[1]), "one CPU quota");
        var cpuBefore = counters(cgroup.resolve("cpu.stat"));
        Thread sampler = Thread.startVirtualThread(this::sampleChildren);
        try (var database = new StabilityPipelineDatabase(); var context = context(database)) {
            capacity = context.getBean(ImageResourceCapacity.class);
            shared = context.getBean(SharedPlaceImageWorkerUseCase.class);
            privateCodec = (ProcessImageCodec) field(context.getBean(PlaceImageWorkerRuntime.class), "codec");
            sharedCodec = (ProcessImageCodec) field(shared, "codec");
            ocr = context.getBean(CpuImageOcr.class);
            require(context.getBeansOfType(ImageResourceCapacity.class).size() == 1, "one governor");
            for (Object resource : List.of(privateCodec, sharedCodec, ocr)) {
                Object bridge = field(resource, resource == ocr ? "capacity" : "processCapacity");
                require(field(bridge, "capacity") == capacity, "production singleton identity");
            }
            ScopedImageLoopbackFixture.install(sharedCodec);
            startHttp();
            try (var providers=new StabilityProviderRuntime(http,database);
                 var extraction=new StabilityExtractionPipeline(database,providers,context.getBean(com.pinpop.extractionocr.application.port.in.RecognizeImageText.class),fixtures)) {
            var enrichment=new StabilityEnrichmentPipeline(database,providers,shared);
            progress("actual extraction4/enrichment10 pipeline");
            cases.add(enrichment.campaign(10,extraction,()->measurements.currentOcr.get()==1&&measurements.codecWaiting.get()>0));
            progress("actual extraction4/enrichment50 pipeline");
            cases.add(enrichment.campaign(50,extraction,()->measurements.currentOcr.get()==1&&measurements.codecWaiting.get()>0));
            progress("maximum image inputs");
            maximumInputs();
            progress("FIFO and mixed legacy/shared/OCR contention");
            fairness();
            legacyContention();
            progress("actual lost fence and recovery");
            cases.add(enrichment.fencedImage(capacity,()->measurements.codecWaiting.get()>0));
            progress("OCR recognition and failure recovery");
            actualOcr("ocr-dense.jpg", false);
            faults();
            recovery();
            awaitEmpty();
            require(measurements.acquired.get() == measurements.released.get(), "lease leak");
            require(measurements.maxUnits.get() <= 2 && measurements.maxCodec.get() <= 2
                    && measurements.maxOcr.get() <= 1 && measurements.overlap.get() == 0, "governor bounds");
            require(measurements.maxCodec.get() == 2 && measurements.maxOcr.get() == 1, "actual contention coverage");
            require(physicalCodec.get() == 2 && physicalOcr.get() == 1 && physicalOverlap.get() == 0,
                    "physical bounds/coverage: codec="+physicalCodec+", ocr="+physicalOcr+", overlap="+physicalOverlap);
            require(sampleFailures.isEmpty(), "PID sampling unavailable");
            require(gets.values().stream().allMatch(count -> count.get() == 1), "duplicate image HTTP dispatch");
            long files;
            try (var walk = Files.walk(storage)) { files = walk.filter(path -> path.toString().endsWith(".webp")).count(); }
            long pipelineImages=enrichment.published(database.identities.keySet());
            require(files == publications.size()+pipelineImages && pipelineImages==61, "actual local/DB publications");
            require(unexpected.get() == 0 && latePublications.get() == 0, "unexpected result/publication");
            require(providers.maxGemini.get()<=4&&providers.enrichmentModelCalls.get()>0&&providers.captionCalls.get()>=8,"shared actual provider capacity/calls");
            pipelineSummary.put("publishedImages",pipelineImages);pipelineSummary.put("geminiCalls",providers.geminiCalls.get());
            pipelineSummary.put("maxGemini",providers.maxGemini.get());pipelineSummary.put("extractionCompleted",extraction.completed.get());
            pipelineSummary.put("maxExtractionWorkers",extraction.maxActive.get());pipelineSummary.put("maxEnrichmentWorkers",enrichment.maxActive.get());
            }
        } finally {
            if (http != null) http.stop(0);
            if (httpExecutor != null) httpExecutor.shutdownNow();
            sampling.set(false);
            sampler.join(2000);
        }
        awaitEmpty();
        long peak = Long.parseLong(Files.readString(cgroup.resolve("memory.peak")).trim());
        var memoryEvents = counters(cgroup.resolve("memory.events"));
        var cpuAfter = counters(cgroup.resolve("cpu.stat"));
        require(peak <= 1536L * 1024 * 1024, "whole cgroup peak exceeds 1536MiB: " + peak);
        require(memoryEvents.getOrDefault("oom", -1L) == 0 && memoryEvents.getOrDefault("oom_kill", -1L) == 0, "OOM");
        var result = new LinkedHashMap<String, Object>();
        result.put("version", 1); result.put("result", "PASS"); result.put("elapsedMs", millis(started));
        result.put("memoryPeakBytes", peak); result.put("memoryEvents", memoryEvents);
        var cpuDelta = new TreeMap<String, Long>(); cpuAfter.forEach((key,value) -> cpuDelta.put(key,value-cpuBefore.getOrDefault(key,0L)));
        result.put("cpuDelta",cpuDelta); result.put("maxPhysicalCodec",physicalCodec.get()); result.put("maxPhysicalOcr",physicalOcr.get());
        result.put("physicalOverlap",physicalOverlap.get()); result.put("acquired",measurements.acquired.get()); result.put("released",measurements.released.get());
        result.put("resourceWaitMs",percentiles(measurements.waits)); result.put("childExecutionMs",percentiles(measurements.executions));
        result.put("publications",publications.size()+((Number)pipelineSummary.get("publishedImages")).longValue()); result.put("latePublications",latePublications.get());
        result.put("pipeline",pipelineSummary);
        result.put("imageHttpRequests",gets.size()); result.put("duplicateImageDispatch",gets.values().stream().filter(v->v.get()>1).count());
        result.put("unexpectedFailures",unexpected.get()); result.put("cases",cases);
        result.put("scope","Production image/OCR bootstrap, real extraction/enrichment services and JDBC stores, isolated synthetic provider HTTP. DB has a separate cgroup. AMD64 emulation is not a production latency SLA.");
        System.out.println("PINPOP_STABILITY_RESULT=" + JsonMapper.builder().build().writeValueAsString(result));
    }

    private static void progress(String stage) { System.out.println("PINPOP_STABILITY_STAGE="+stage); }

    private AnnotationConfigApplicationContext context(StabilityPipelineDatabase database) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("worker", "local-compose");
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                "pinpop.enrichment-worker.capacity-profile=balanced", "pinpop.place-images.collection-enabled=true",
                "pinpop.place-images.bucket=fixture-images", "pinpop.place-images.region=ap-northeast-2",
                "PINPOP_SHARED_IMAGE_STORAGE_MODE=LOCAL_VOLUME", "PINPOP_SHARED_LOCAL_DEVELOPER_ENABLED=true",
                "PINPOP_SHARED_LOCAL_IMAGE_DIRECTORY=" + storage);
        context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (!(bean instanceof ImageResourceObservationPort original)) return bean;
                return (ImageResourceObservationPort) observation -> { original.observe(observation); measurements.observe(observation); };
            }
        });
        context.registerBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
        context.registerBean(JdbcClient.class, () -> database.jdbc);
        context.registerBean(JdbcTransactionManager.class, () -> database.manager);
        context.register(WorkerResourceBootstrapConfiguration.class, PlaceImageWorkerConfiguration.class,
                SharedImageWorkerConfiguration.class, ExtractionOcrConfiguration.class);
        context.refresh();
        return context;
    }

    private void maximumInputs() throws Exception {
        for (String format : List.of("jpg","png","webp")) {
            byte[] data = Files.readAllBytes(fixtures.resolve("codec." + format));
            require(data.length == 8 * 1024 * 1024, "maximum encoded bytes");
            for (int mode = 0; mode < 3; mode++) {
                long start = System.nanoTime();
                var codec = mode == 2 ? sharedCodec : privateCodec;
                var encoded = switch (mode) {
                    case 0 -> codec.encode(data, Duration.ofSeconds(60));
                    case 1 -> codec.encodeNaverDirect(data, Duration.ofSeconds(60));
                    default -> codec.encodeShared(data, Duration.ofSeconds(60));
                };
                require(encoded.width() == 1280 && encoded.height() == 1280 && encoded.inputByteCount() == data.length, "actual maximum decode");
                publish(UUID.randomUUID(),encoded.bytes());
                cases.add(Map.of("case","maximum-"+format+"-mode"+mode,"result","SUCCESS","elapsedMs",millis(start)));
            }
        }
    }

    private void fairness() throws Exception {
        // Reserve one actual capacity unit, queue the real OCR first, then a codec. The second
        // unit must remain idle until OCR can atomically acquire two; no partial acquisition.
        var held = capacity.acquire(ImageResourceCapacity.Kind.CODEC, System.nanoTime()+TimeUnit.SECONDS.toNanos(20),()->true);
        int offset = measurements.order.size();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> actualOcr("ocr-blank.jpg",true));
            waitUntil(() -> measurements.ocrWaiting.get()>0, 5000, "queued OCR");
            var second = executor.submit(() -> {
                try { return sharedCodec.encodeShared(Files.readAllBytes(fixtures.resolve("small.png")),Duration.ofSeconds(60)); }
                catch (Exception failure) { throw new RuntimeException(failure); }
            });
            waitUntil(() -> measurements.codecWaiting.get()>0,5000,"queued codec");
            require(!first.isDone() && !second.isDone(),"FIFO bypass");
            held.close(); first.get(90,TimeUnit.SECONDS); second.get(30,TimeUnit.SECONDS);
        } finally { held.close(); }
        var grants = measurements.order.subList(offset,measurements.order.size());
        require(grants.size()>=2 && grants.get(0).equals("OCR") && grants.get(1).equals("CODEC"),"atomic FIFO order");
        cases.add(Map.of("case","atomic-fifo","result","SUCCESS"));
    }

    private void legacyContention() throws Exception {
        var outcomes = new ConcurrentHashMap<String,String>();
        try(var executor=Executors.newFixedThreadPool(5)) {
            var recognition=executor.submit(()->actualOcr("ocr-blank.jpg",true));
            waitUntil(()->measurements.currentOcr.get()==1,10000,"OCR before mixed modes");
            List<Future<?>> calls=new ArrayList<>();
            for(int mode=0;mode<4;mode++) {
                final int selected=mode;
                calls.add(executor.submit(()->{
                    try {
                        byte[] input=Files.readAllBytes(fixtures.resolve("codec.png"));
                        var result=switch(selected){
                            case 0->privateCodec.encode(input,Duration.ofSeconds(60));
                            case 1->sharedCodec.encodeNaverDirect(input,Duration.ofSeconds(60));
                            case 2->privateCodec.encodeShared(input,Duration.ofSeconds(60));
                            default->sharedCodec.encodeShared(input,Duration.ofSeconds(60));
                        };
                        publish(UUID.randomUUID(),result.bytes());outcomes.put("mode"+selected,"SUCCESS");
                    } catch(ImageFailure failure) {
                        // Legacy keeps its original five-second total, including contention.
                        require(selected<2&&failure.reason()==ImageFailure.Reason.TIMEOUT,"unexpected mixed mode failure");
                        outcomes.put("mode"+selected,"EXPECTED_LEGACY_TOTAL_TIMEOUT");
                    } catch(Exception failure){throw new RuntimeException(failure);}
                }));
            }
            for(var call:calls)call.get(90,TimeUnit.SECONDS);
            recognition.get(90,TimeUnit.SECONDS);
        }
        require(outcomes.size()==4&&outcomes.get("mode2").equals("SUCCESS")&&outcomes.get("mode3").equals("SUCCESS"),"mixed mode completion");
        cases.add(Map.of("case","legacy-shared-ocr-contention","outcomes",new TreeMap<>(outcomes)));
        awaitEmpty();
    }

    private Void actualOcr(String name, boolean six) throws Exception {
        long start = System.nanoTime();
        var result = ocr.recognize(Files.readAllBytes(fixtures.resolve(name)),Instant.now().plusSeconds(90),()->true);
        require(result.status()==CpuImageOcr.Status.SUCCESS && result.width()==8000 && result.height()==4000,"actual pinned OCR: "+result.status());
        require(six?result.cropCount()==6:result.lines().size()>=10,"OCR inference/6-crop coverage");
        cases.add(Map.of("case",name,"result",result.status().name(),"cropCount",result.cropCount(),"recognizedLines",result.lines().size(),"elapsedMs",millis(start)));
        return null;
    }

    private void faults() throws Exception {
        int before = publications.size();
        for (String mode:List.of("429","slow")) {
            try {
                var value=shared.processScoped(uri("fault-"+mode,mode),Duration.ofMillis(mode.equals("slow")?500:5000),Map.of());
                latePublications.incrementAndGet(); publish(UUID.randomUUID(),value.bytes());
                throw new AssertionError("fault succeeded");
            } catch (SharedPlaceImageWorkerUseCase.Failure failure) {
                require(mode.equals("slow") ? failure.reason()==SharedPlaceImageWorkerUseCase.FailureReason.TIMEOUT
                        : failure.reason()==SharedPlaceImageWorkerUseCase.FailureReason.RATE_LIMITED,"typed HTTP fault: "+failure.reason());
                cases.add(Map.of("case","image-http-"+mode,"result",failure.reason().name()));
            }
            awaitEmpty();
        }
        // Kill/cancel the actual pinned Python child, not a sleep replacement.
        for (String mode:List.of("cancel","timeout","kill")) {
            var permitted = new AtomicBoolean(true);
            try (var executor = Executors.newSingleThreadExecutor()) {
                var call=executor.submit(() -> ocr.recognize(Files.readAllBytes(fixtures.resolve("ocr-dense.jpg")),
                        Instant.now().plusMillis(mode.equals("timeout")?1200:90000),permitted::get));
                waitUntil(()->activeOcr()!=null,10000,"actual OCR fault child");
                if(mode.equals("cancel")) permitted.set(false);
                if(mode.equals("kill")) activeOcr().destroyForcibly();
                var result=call.get(10,TimeUnit.SECONDS);
                require(result.status()==switch(mode){case "cancel"->CpuImageOcr.Status.CANCELLED;case "timeout"->CpuImageOcr.Status.TIMED_OUT;default->CpuImageOcr.Status.FAILED;},"OCR fault status: "+result.status());
                cases.add(Map.of("case","actual-ocr-"+mode,"result",result.status().name()));
            }
            awaitEmpty();
        }
        // An oversized IPC response cannot be emitted by the bounded real worker. Inject only
        // the malicious pipe producer; keep the same production engine, governor and parser.
        Field command=ocr.getClass().getDeclaredField("command"); command.setAccessible(true);
        Object original=command.get(ocr);
        try {
            command.set(ocr,List.of("/app/ocr/venv/bin/python","-I","-B","-c","import sys;sys.stdin.buffer.read();sys.stdout.buffer.write(b'x'*(2*1024*1024+1));sys.stdout.flush()"));
            var result=ocr.recognize(Files.readAllBytes(fixtures.resolve("small.png")),Instant.now().plusSeconds(10),()->true);
            require(result.status()==CpuImageOcr.Status.FAILED,"oversized IPC rejected");
            cases.add(Map.of("case","synthetic-oversized-ocr-ipc","result",result.status().name()));
        } finally { command.set(ocr,original); }
        awaitEmpty();
        require(publications.size()==before,"failure published output");
        var held=capacity.acquire(ImageResourceCapacity.Kind.OCR,System.nanoTime()+TimeUnit.SECONDS.toNanos(5),()->true);
        try {
            try { shared.processScoped(uri("guard-must-not-dispatch","small.png"),Duration.ofMillis(50),Map.of()); throw new AssertionError("queue timeout expected"); }
            catch(SharedPlaceImageWorkerUseCase.Failure failure){ require(failure.reason()==SharedPlaceImageWorkerUseCase.FailureReason.QUEUE_TIMEOUT,"queue timeout"); }
            require(!gets.containsKey("guard-must-not-dispatch"),"predispatch HTTP");
        } finally { held.close(); }
        cases.add(Map.of("case","predispatch-timeout","requests",0));
    }

    private void recovery() throws Exception {
        var encoded=shared.processScoped(uri("recovery","small.png"),Duration.ofSeconds(30),Map.of());
        publish(UUID.randomUUID(),encoded.bytes()); actualOcr("ocr-blank.jpg",true);
        cases.add(Map.of("case","post-fault-recovery","result","SUCCESS"));
    }
    private Process activeOcr() { try { return (Process)field(ocr,"active"); } catch(Exception failure){throw new RuntimeException(failure);} }
    private void publish(UUID id,byte[] bytes) {
        require(publications.add(id),"duplicate publication");
        shared.put(id,bytes,Duration.ofSeconds(30));
    }
    private void startHttp() throws Exception {
        http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),16);
        httpExecutor=new ThreadPoolExecutor(8,8,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32),new ThreadPoolExecutor.AbortPolicy());
        http.setExecutor(httpExecutor);
        http.createContext("/",exchange->{
            String[] parts=exchange.getRequestURI().getPath().split("/");
            String id=parts[1],name=parts[2]; gets.computeIfAbsent(id,key->new AtomicInteger()).incrementAndGet();
            try {
                if(name.equals("429")){exchange.getResponseHeaders().add("Retry-After","1");exchange.sendResponseHeaders(429,-1);return;}
                if(name.equals("slow")){Thread.sleep(1500);name="small.png";}
                require(List.of("small.png","codec.jpg","codec.png","codec.webp").contains(name),"fixture route");
                exchange.getResponseHeaders().add("Content-Type",name.endsWith("jpg")?"image/jpeg":name.endsWith("png")?"image/png":"image/webp");
                Path file=fixtures.resolve(name);exchange.sendResponseHeaders(200,Files.size(file));
                try(var in=Files.newInputStream(file)){in.transferTo(exchange.getResponseBody());}
            } catch(java.io.IOException ignored) { /* expected killed caller */ }
            catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
            finally {exchange.close();}
        });
        http.start();
    }
    private URI uri(String id,String name){return URI.create("https://images.example.org:"+http.getAddress().getPort()+"/"+id+"/"+name);}
    private void sampleChildren() {
        while(sampling.get()) {
            try {
                // These are the real ProcessBuilder handles, independent of resource leases.
                // On Apple AMD64 emulation both executable names are /run/rosetta/rosetta;
                // classifying by executable name silently misses every real child.
                var codecProcesses=new ArrayList<Process>();
                for(var codec:new ProcessImageCodec[]{privateCodec,sharedCodec})if(codec!=null){
                    @SuppressWarnings("unchecked") var children=(Set<Process>)field(codec,"children");
                    codecProcesses.addAll(children);
                }
                Process ocrProcess=ocr==null?null:activeOcr();
                int ocrs=ocrProcess!=null&&ocrProcess.isAlive()?1:0;
                int codecs=(int)codecProcesses.stream().filter(Process::isAlive).count();
                // A transition can occur between snapshots; reconfirm overlap against actual PIDs.
                if(codecs>0&&ocrs>0){ocrs=ocrProcess.isAlive()?1:0;codecs=(int)codecProcesses.stream().filter(Process::isAlive).count();}
                physicalCodec.accumulateAndGet(codecs,Math::max);physicalOcr.accumulateAndGet(ocrs,Math::max);
                if(codecs>0&&ocrs>0)physicalOverlap.incrementAndGet();
                if(codecs>2||ocrs>1)sampleFailures.add("physical process bound");
                Thread.sleep(5);
            } catch(InterruptedException stop){Thread.currentThread().interrupt();return;}
            catch(Exception failure){sampleFailures.add(failure.getClass().getSimpleName());return;}
        }
    }
    private void awaitEmpty() throws Exception {
        waitUntil(()->ProcessHandle.current().descendants().noneMatch(ProcessHandle::isAlive)
                &&measurements.acquired.get()==measurements.released.get(),10000,"children and leases released");
    }
    private static Object field(Object bean,String name)throws Exception{Field field=bean.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(bean);}
    private static void waitUntil(java.util.function.BooleanSupplier predicate,long timeout,String message)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeout);
        while(!predicate.getAsBoolean()){if(System.nanoTime()>=deadline)throw new AssertionError(message);Thread.sleep(5);}
    }
    private static void require(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    private static long millis(long from){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-from);}
    private static Map<String,Long> counters(Path path)throws Exception{
        Map<String,Long> values=new TreeMap<>();for(String line:Files.readAllLines(path)){String[] pair=line.split(" ");values.put(pair[0],Long.valueOf(pair[1]));}return values;
    }
    private static Map<String,Long> percentiles(List<Long> values){
        if(values.isEmpty())return Map.of();var sorted=values.stream().sorted().toList();
        return Map.of("count",(long)sorted.size(),"p50",sorted.get((int)Math.ceil(sorted.size()*.50)-1),"p95",sorted.get((int)Math.ceil(sorted.size()*.95)-1),"max",sorted.getLast());
    }
    private static final class Measurements implements ImageResourceObservationPort {
        final AtomicInteger acquired=new AtomicInteger(),released=new AtomicInteger(),maxUnits=new AtomicInteger(),maxCodec=new AtomicInteger(),maxOcr=new AtomicInteger(),overlap=new AtomicInteger();
        final AtomicInteger ocrWaiting=new AtomicInteger(),codecWaiting=new AtomicInteger(),currentOcr=new AtomicInteger();
        final List<Long> waits=new CopyOnWriteArrayList<>(),executions=new CopyOnWriteArrayList<>();
        final List<String> order=new CopyOnWriteArrayList<>();long revision;
        public synchronized void observe(Observation event){
            var snapshot=event.snapshot();
            maxUnits.accumulateAndGet(snapshot.units(),Math::max);maxCodec.accumulateAndGet(snapshot.codecChildren(),Math::max);maxOcr.accumulateAndGet(snapshot.ocrChildren(),Math::max);
            if(snapshot.codecChildren()>0&&snapshot.ocrChildren()>0)overlap.incrementAndGet();
            if(snapshot.revision()>revision){revision=snapshot.revision();ocrWaiting.set(snapshot.ocrWaiters());codecWaiting.set(snapshot.codecWaiters());currentOcr.set(snapshot.ocrChildren());}
            if(event.phase()==Phase.ACQUIRED){acquired.incrementAndGet();order.add(event.kind().name());}
            if(event.phase()==Phase.RELEASED)released.incrementAndGet();
            if(event.phase()==Phase.ACQUIRED&&event.waitDuration()!=null)waits.add(event.waitDuration().toMillis());
            if(event.phase()==Phase.RELEASED&&event.childDuration()!=null)executions.add(event.childDuration().toMillis());
        }
    }
}
