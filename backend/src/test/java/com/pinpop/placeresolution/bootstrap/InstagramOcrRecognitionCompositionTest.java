package com.pinpop.placeresolution.bootstrap;

import com.pinpop.extractionocr.application.port.in.RecognizeImageText;
import com.pinpop.extractionocr.application.port.out.CpuImageOcr;
import com.pinpop.extractionocr.application.service.WorkerImageTextRecognition;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class InstagramOcrRecognitionCompositionTest {
    @Test void productionBridgeCarriesBothSignalsAndOriginalDeadlineThroughTheWorkerPort() {
        byte[] image={1,2};Instant until=Instant.now().plusSeconds(4);
        BooleanSupplier cheap=()->true, authority=()->false;
        var probes=new AtomicInteger();
        CpuImageOcr engine=new CpuImageOcr(){
            public Result recognize(byte[] bytes,Instant deadline,BooleanSupplier permitted){throw new AssertionError("downgraded OCR");}
            public Result recognize(byte[] bytes,Instant deadline,BooleanSupplier permitted,BooleanSupplier current){
                assertThat(bytes).isSameAs(image);assertThat(deadline).isEqualTo(until);
                assertThat(permitted).isSameAs(cheap);assertThat(current).isSameAs(authority);
                probes.incrementAndGet();return Result.failed(current.getAsBoolean()?Status.FAILED:Status.CANCELLED);
            }
            public void close(){}
        };
        var bridge=PlaceResolutionBootstrapConfiguration.ocrRecognition(new WorkerImageTextRecognition(engine));
        assertThat(bridge.recognize(image,until,cheap,authority).success()).isFalse();
        assertThat(probes).hasValue(1);
    }
    @Test void unsupportedAuthorityAwareAdaptersFailClosedWithoutLegacyInvocation() {
        byte[] image={1};Instant until=Instant.now().plusSeconds(4);
        BooleanSupplier ignored=()->{throw new AssertionError("unsupported adapter consulted authority");};
        InstagramOcrRecognition legacy=(a,b,c)->{throw new AssertionError("legacy OCR invoked");};
        RecognizeImageText legacyWorker=(a,b,c)->{throw new AssertionError("legacy Worker OCR invoked");};
        assertThat(legacy.recognize(image,until,()->true,ignored).success()).isFalse();
        assertThat(legacyWorker.recognize(image,until,()->true,ignored).status()).isEqualTo(RecognizeImageText.Status.CANCELLED);
        assertThat(PlaceResolutionBootstrapConfiguration.ocrRecognition(legacyWorker).recognize(image,until,()->true,ignored).success()).isFalse();
    }
}
