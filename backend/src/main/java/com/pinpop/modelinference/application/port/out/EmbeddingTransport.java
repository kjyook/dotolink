package com.pinpop.modelinference.application.port.out;

import java.time.Duration;
import java.util.*;

public interface EmbeddingTransport {
    Response embed(ModelProviderSnapshot provider,List<String> inputs,Duration timeout);
    enum Failure { TIMEOUT, CANCELLED, HTTP_ERROR, TRANSPORT_ERROR, INVALID_RESPONSE }
    record Response(List<List<Float>> vectors,Failure failure) {
        public Response { vectors=vectors.stream().map(List::copyOf).toList(); }
        public static Response failed(Failure reason){return new Response(List.of(),reason);}
        @Override public String toString(){return "EmbeddingTransportResponse[redacted]";}
    }
}
