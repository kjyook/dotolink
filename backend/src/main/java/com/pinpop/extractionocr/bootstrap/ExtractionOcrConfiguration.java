package com.pinpop.extractionocr.bootstrap;

import com.pinpop.extractionocr.application.port.in.RecognizeImageText;
import com.pinpop.extractionocr.application.port.out.CpuImageOcr;
import com.pinpop.extractionocr.application.service.WorkerImageTextRecognition;
import com.pinpop.extractionocr.infrastructure.PythonCpuImageOcr;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

@WorkerRuntime
@Lazy
public class ExtractionOcrConfiguration {

    @Bean
    CpuImageOcr cpuImageOcr(com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity capacity) {
        return new PythonCpuImageOcr(new OcrProcessCapacityBridge(capacity));
    }

    @Bean
    RecognizeImageText recognizeImageText(CpuImageOcr engine) {
        return new WorkerImageTextRecognition(engine);
    }
}
