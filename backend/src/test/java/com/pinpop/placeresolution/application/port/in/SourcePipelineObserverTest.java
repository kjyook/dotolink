package com.pinpop.placeresolution.application.port.in;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class SourcePipelineObserverTest {
    @Test void legacyCommandsKeepNoTimingObserverAndRedactTheirSource() {
        var command=new ResolvePlaceCandidatesCommand("capacity-ticket","https://www.instagram.com/p/PrivateValue/",()->false);
        assertThat(command.pipelineObserver()).isSameAs(SourcePipelineObserver.NONE);
        assertThat(command.toString()).doesNotContain("PrivateValue");
    }
    @Test void observerFaultsNeverEscapeIntoTheProviderPipeline() {
        var calls=new AtomicInteger();var broken=new SourcePipelineObserver(){
            public void stage(Stage stage){calls.incrementAndGet();throw new IllegalStateException("private-sentinel");}
            public void cacheDecision(CacheDecision decision){calls.incrementAndGet();throw new IllegalStateException("private-sentinel");}
            public void geminiRequestStarted(int ordinal){calls.incrementAndGet();throw new IllegalStateException("private-sentinel");}
            public void noDispatch(Disposition disposition){calls.incrementAndGet();throw new IllegalStateException("private-sentinel");}
        };
        assertThatCode(()->{
            SourcePipelineObserver.stage(broken,SourcePipelineObserver.Stage.DIRECT_START);
            SourcePipelineObserver.cache(broken,SourcePipelineObserver.CacheDecision.HIT);
            SourcePipelineObserver.dispatched(broken,1);
            SourcePipelineObserver.noDispatch(broken,SourcePipelineObserver.Disposition.SOURCE_FAILED);
        }).doesNotThrowAnyException();
        assertThat(calls).hasValue(4);
    }
}
