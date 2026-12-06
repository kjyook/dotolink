package com.pinpop.placeimage.bootstrap.worker;
import java.time.Duration;
import com.pinpop.placeimage.application.port.out.NeutralImageObserver;
import io.micrometer.core.instrument.*;
final class NeutralImageMetrics implements NeutralImageObserver {
    private final MeterRegistry registry;private final java.util.function.Supplier<String> policy;
    NeutralImageMetrics forRequest(java.util.function.Supplier<String> policy){return new NeutralImageMetrics(registry,policy);}
    private NeutralImageMetrics(MeterRegistry registry,java.util.function.Supplier<String> policy){this.registry=registry;this.policy=policy;}
    private Tags policy(){String value=policy.get();if(value==null)value="unclaimed";
        if(!java.util.Set.of("naver-direct-images.v1","naver-direct-images.v2","unclaimed").contains(value))throw new IllegalArgumentException("invalid metric policy");
        return Tags.of("policy",value);
    }
    NeutralImageMetrics(MeterRegistry registry){this(registry,()->"naver-direct-images.v1");}
    private void count(String name,Tags tags,double value){registry.counter("pinpop.neutral.images."+name,tags).increment(value);}
    public void transfer(Transfer transfer,boolean success,Duration elapsed,Long bytes){
        var tags=policy().and("operation",transfer.name(),"outcome",success?"SUCCEEDED":"FAILED");count("transfers",tags,1);
        registry.timer("pinpop.neutral.images.transfer.duration",tags).record(elapsed);
        if(bytes==null)count("transfer.bytes.unknown",tags,1);else count("transfer.bytes",tags,bytes);
        count("transfer.cost.unknown",tags,1);
    }
    public void collection(Outcome outcome,Reason reason,int candidates,int attempted,int stored,int quality,int duplicates,Duration elapsed){
        var tags=policy().and("outcome",outcome.name(),"reason",reason.name());count("collections",tags,1);
        count("candidates",tags,candidates);count("attempts",tags,attempted);count("stored",tags,stored);
        count("quality.excluded",tags,quality);count("duplicates",tags,duplicates);registry.timer("pinpop.neutral.images.collection.duration",tags).record(elapsed);
    }
}
