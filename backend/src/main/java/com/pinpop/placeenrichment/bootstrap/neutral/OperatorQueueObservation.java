package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.placeenrichment.infrastructure.persistence.JdbcOperatorEnrichmentStore.Backlog;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;

/** Operator backlog polling shares the Worker scheduler; scrapes never acquire a DB connection. */
final class OperatorQueueObservation {
    private record Sample(Backlog backlog,long capturedNanos) { }
    private final Supplier<Backlog> query;
    private volatile Sample current;

    OperatorQueueObservation(MeterRegistry registry,Supplier<Backlog> query){
        this.query=query;
        gauge(registry,"queue.dispatch.ready",null,null,value->value.dispatchReady()?1:0);
        gauge(registry,"queue","state","WAITING",Backlog::waiting);
        gauge(registry,"queue","state","ELIGIBLE",Backlog::eligible);
        gauge(registry,"queue.age.seconds","phase","ACTIVE",Backlog::oldestSeconds);
        gauge(registry,"queue.age.seconds","phase","ELIGIBLE",Backlog::oldestEligibleSeconds);
    }

    private void gauge(MeterRegistry registry,String suffix,String tag,String value,ToDoubleFunction<Backlog> read){
        try{
            var gauge=Gauge.builder("pinpop.shared.enrichment."+suffix,this,observation->observation.read(read))
                .tag("origin","OPERATOR");
            if(tag!=null)gauge.tag(tag,value);
            gauge.register(registry);
        }catch(RuntimeException unavailable){ /* Meter registration is optional. */ }
    }

    private double read(ToDoubleFunction<Backlog> value){
        var sample=current;
        return sample==null||System.nanoTime()-sample.capturedNanos()>TimeUnit.SECONDS.toNanos(30)
            ?Double.NaN:value.applyAsDouble(sample.backlog());
    }

    void refresh(){
        try{
            var value=query.get();
            current=value==null?null:new Sample(value,System.nanoTime());
        }catch(RuntimeException unavailable){
            current=null;
        }
    }
}
