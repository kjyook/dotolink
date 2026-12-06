package com.pinpop.opsobservability.infrastructure.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.ToDoubleFunction;

/** Read the container's charged memory, including child processes and filesystem cache. */
public final class WorkerContainerMemory implements AutoCloseable {
    private static final Path ROOT=Path.of("/sys/fs/cgroup");
    private static final long STALE_NANOS=TimeUnit.SECONDS.toNanos(30);
    private static final long V1_UNLIMITED=0x7fff_ffff_ffff_f000L;
    private final ScheduledExecutorService scheduler;
    private final Path usage;
    private final Path limit;
    private final boolean v1;
    private final LongSupplier clock;
    private volatile Sample latest;

    private record Sample(long current,long limit,long sampledAt) { }

    public WorkerContainerMemory(MeterRegistry registry){
        this(registry,ROOT,System::nanoTime,true);
    }

    WorkerContainerMemory(MeterRegistry registry,Path root,LongSupplier clock,boolean poll){
        this.clock=clock;
        v1=Files.notExists(root.resolve("cgroup.controllers"));
        usage=root.resolve(v1?"memory/memory.usage_in_bytes":"memory.current");
        limit=root.resolve(v1?"memory/memory.limit_in_bytes":"memory.max");
        scheduler=poll?Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform()
            .daemon().name("pinpop-worker-memory").factory()):null;
        gauge(registry,"current.bytes",Sample::current);
        gauge(registry,"limit.bytes",Sample::limit);
        gauge(registry,"ratio",value->(double)value.current()/value.limit());
        if(scheduler!=null)scheduler.scheduleWithFixedDelay(this::refresh,0,10,TimeUnit.SECONDS);
    }

    private void gauge(MeterRegistry registry,String suffix,ToDoubleFunction<Sample> read){
        try{
            Gauge.builder("pinpop.worker.memory."+suffix,this,sampler->sampler.read(read)).register(registry);
        }catch(RuntimeException unavailable){ /* The Worker remains available without a meter. */ }
    }

    private double read(ToDoubleFunction<Sample> read){
        var value=latest;
        return value==null||clock.getAsLong()-value.sampledAt()>STALE_NANOS?Double.NaN:read.applyAsDouble(value);
    }

    void refresh(){
        try{
            long current=readKernelNumber(usage), maximum=readKernelNumber(limit);
            latest=maximum==0||v1&&maximum>=V1_UNLIMITED?null:new Sample(current,maximum,clock.getAsLong());
        }catch(IOException|RuntimeException unavailable){
            latest=null;
        }
    }

    private static long readKernelNumber(Path path)throws IOException{
        try(var input=Files.newInputStream(path)){
            byte[] bytes=input.readNBytes(32);
            if(bytes.length==32)throw new IOException("invalid cgroup value");
            String value=new String(bytes,StandardCharsets.US_ASCII).strip();
            if(!value.matches("[0-9]{1,19}"))throw new IOException("unavailable cgroup value");
            return Long.parseLong(value);
        }
    }

    @Override public void close(){
        if(scheduler!=null)scheduler.shutdownNow();
    }
}
