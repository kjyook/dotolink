package com.pinpop.modelinference.application.service;

import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.modelinference.application.port.out.*;
import java.time.Duration;
import java.util.*;

/** W2 owns paid admission/concurrency. This capability checks runtime policy before resolving a credential. */
public final class EmbedTextService implements EmbedTextUseCase {
    private final ModelProviderConfigurationSource configuration;
    private final RecommendationModelPolicy policy;
    private final Optional<EmbeddingTransport> transport;
    public EmbedTextService(ModelProviderConfigurationSource configuration,RecommendationModelPolicy policy,Optional<EmbeddingTransport> transport){
        this.configuration=configuration;this.policy=policy;this.transport=transport;
    }
    @Override public Result embed(Request request){
        if(request.cancellation().isCancelled()||Thread.currentThread().isInterrupted())return Result.failed(Failure.CANCELLED);
        if(!policy.permitsRecommendationInputs()||transport.isEmpty())return Result.failed(Failure.UNAVAILABLE);
        var resolved=configuration.resolve();
        if(!(resolved instanceof ModelProviderResolution.Resolved configured))return Result.failed(Failure.UNAVAILABLE);
        Duration timeout=request.timeout().compareTo(Duration.ofSeconds(15))<0?request.timeout():Duration.ofSeconds(15);
        if(configured.snapshot().requestTimeout().compareTo(timeout)<0)timeout=configured.snapshot().requestTimeout();
        var result=transport.get().embed(configured.snapshot(),request.inputs(),timeout);
        return result.failure()==null?new Result(result.vectors(),null):Result.failed(Failure.valueOf(result.failure().name()));
    }
}
