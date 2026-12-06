package com.pinpop.recommendation.bootstrap;

import com.pinpop.modelinference.application.port.in.EmbedTextUseCase;
import com.pinpop.recommendation.application.port.out.EmbeddingPort;
import com.pinpop.recommendation.domain.Vector768;
import java.time.Duration;
import java.util.List;

/** The only mapping seam to modelinference; provider internals never cross a feature boundary. */
public final class ModelEmbeddingAdapter implements EmbeddingPort {
    private final EmbedTextUseCase model;
    public ModelEmbeddingAdapter(EmbedTextUseCase model){this.model=model;}
    @Override public Result embed(List<String> inputs,Duration timeout){
        var result=model.embed(new EmbedTextUseCase.Request(inputs,timeout,Thread.currentThread()::isInterrupted));
        return new Result(result.vectors().stream().map(Vector768::from).toList(),result.failure()==null?null:result.failure().name());
    }
}
