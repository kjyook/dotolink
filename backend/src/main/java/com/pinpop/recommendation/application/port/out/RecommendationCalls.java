package com.pinpop.recommendation.application.port.out;
import java.time.Duration;
import java.util.*;
/** Composition owns paid admission, model policy and the shared provider coordinator. */
public interface RecommendationCalls {
    Session open(UUID owner,long deadlineNanos);
    interface Session extends AutoCloseable {
        EmbeddingPort.Result embed(List<String> inputs,Duration timeout);
        String generate(String query,String preference,String mode,List<Candidate> candidates,Duration timeout);
        void close();
    }
    record Candidate(UUID placeId,String document) { }
}
