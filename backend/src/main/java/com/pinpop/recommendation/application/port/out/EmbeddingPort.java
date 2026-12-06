package com.pinpop.recommendation.application.port.out;

import com.pinpop.recommendation.domain.Vector768;
import java.time.Duration;
import java.util.List;

/** W2 reserves budget and provider capacity before invoking this capability. */
@FunctionalInterface
public interface EmbeddingPort {
    Result embed(List<String> inputs,Duration timeout);
    record Result(List<Vector768> vectors,String failure) {
        public Result { vectors=List.copyOf(vectors); }
        @Override public String toString(){return "RecommendationEmbeddingResult[redacted]";}
    }
}
