package com.pinpop.modelinference.application.port.in;

import java.time.Duration;
import java.util.*;

/** Text-only, one independent Content per input in the one approved embedding space. */
public interface EmbedTextUseCase {
    Result embed(Request request);
    record Request(List<String> inputs, Duration timeout, CancellationSignal cancellation) {
        public Request {
            inputs=List.copyOf(inputs);Objects.requireNonNull(timeout);Objects.requireNonNull(cancellation);
            if(inputs.isEmpty()||inputs.size()>20||inputs.stream().anyMatch(s->s==null||s.isBlank())||timeout.isNegative()||timeout.isZero())throw new IllegalArgumentException("Invalid embedding request");
        }
        @Override public String toString(){return "EmbeddingRequest[redacted]";}
    }
    enum Failure { UNAVAILABLE, TIMEOUT, CANCELLED, HTTP_ERROR, TRANSPORT_ERROR, INVALID_RESPONSE }
    record Result(List<List<Float>> vectors, Failure failure) {
        public Result {
            vectors=vectors.stream().map(List::copyOf).toList();
            if(failure!=null&&!vectors.isEmpty())throw new IllegalArgumentException("Invalid embedding result");
        }
        public static Result failed(Failure reason){return new Result(List.of(),Objects.requireNonNull(reason));}
        @Override public String toString(){return "EmbeddingResult[success="+(failure==null)+"]";}
    }
}
