package com.pinpop.modelinference.infrastructure.gemini;

import com.pinpop.modelinference.application.port.out.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.*;
import java.nio.*;
import java.nio.charset.*;
import java.time.Duration;
import java.util.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The bounded HTTP implementation is shared with generation; embedding has its own 512KiB cap and usage parser. */
public final class GeminiEmbeddingTransport implements EmbeddingTransport {
    public static final String MODEL="gemini-embedding-2";
    public static final String OPERATION="batch_embed_contents";
    public static final int RESPONSE_CAP=512*1024;
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final GeminiHttpTransport http;
    private final ProviderUsageObserver observer;
    public GeminiEmbeddingTransport(GeminiHttpTransport http,ProviderUsageObserver observer){this.http=http;this.observer=ProviderUsageObserver.safe(observer);}
    @Override public Response embed(ModelProviderSnapshot provider,List<String> inputs,Duration timeout){
        if(inputs.isEmpty()||inputs.size()>20)throw new IllegalArgumentException("Embedding batch limit");
        var base=GeminiProtocol.allowedBaseUri(provider.baseUri());
        if(base==null)return Response.failed(Failure.TRANSPORT_ERROR);
        var call=observer.open(OPERATION,MODEL);
        boolean dispatched=false,usageRecorded=false;
        try {
            var requests=inputs.stream().map(text->Map.of("model","models/"+MODEL,"content",Map.of("parts",List.of(Map.of("text",text))),
                    "embedContentConfig",Map.of("outputDimensionality",768))).toList();
            byte[] body=JSON.writeValueAsBytes(Map.of("requests",requests));
            var request=HttpRequest.newBuilder(base.resolve("/v1beta/models/"+MODEL+":batchEmbedContents"))
                    .timeout(timeout).header("x-goog-api-key",provider.credential()).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            if(Thread.currentThread().isInterrupted())return Response.failed(Failure.CANCELLED);
            call.dispatched();dispatched=true;
            var response=http.send(request,RESPONSE_CAP);
            if(response.statusCode()<200||response.statusCode()>=300){call.result("http_error");return Response.failed(Failure.HTTP_ERROR);}
            byte[] bytes=response.body();
            if(bytes.length>RESPONSE_CAP)throw new GeminiResponseTooLargeException();
            String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode root=JSON.readTree(text);
            // Usage is independently observed, even when the numerical response is invalid.
            JsonNode tokens=root.path("usageMetadata").path("promptTokenCount");
            boolean usage=tokens.isIntegralNumber()&&tokens.canConvertToLong()&&tokens.longValue()>=0;
            call.usage(usage?Map.of("input_uncached_token",BigDecimal.valueOf(tokens.longValue())):Map.of(),usage,usage?"estimated":"missing_usage",null);usageRecorded=true;
            JsonNode embeddings=root.path("embeddings");
            if(!embeddings.isArray()||embeddings.size()!=inputs.size())throw new IllegalArgumentException("Embedding count mismatch");
            var vectors=new ArrayList<List<Float>>();
            for(JsonNode embedding:embeddings){
                JsonNode values=embedding.path("values");
                if(!values.isArray()||values.size()!=768)throw new IllegalArgumentException("Embedding shape mismatch");
                var vector=new ArrayList<Float>(768);boolean nonzero=false;
                for(JsonNode value:values){
                    if(!value.isNumber())throw new IllegalArgumentException("Embedding number required");
                    float number=value.floatValue();
                    if(!Float.isFinite(number))throw new IllegalArgumentException("Embedding must be finite");
                    vector.add(number);nonzero|=number!=0;
                }
                if(!nonzero)throw new IllegalArgumentException("Embedding must be nonzero");
                vectors.add(List.copyOf(vector));
            }
            call.result("success");return new Response(vectors,null);
        } catch(HttpTimeoutException timeoutFailure){call.result("timeout");return Response.failed(Failure.TIMEOUT);
        } catch(InterruptedException cancelled){Thread.currentThread().interrupt();call.result("cancelled");return Response.failed(Failure.CANCELLED);
        } catch(GeminiResponseTooLargeException|GeminiProtocolException|IllegalArgumentException invalid){call.result("invalid_response");return Response.failed(Failure.INVALID_RESPONSE);
        } catch(IOException transport){call.result("transport_error");return Response.failed(Failure.TRANSPORT_ERROR);
        } catch(RuntimeException invalid){call.result("invalid_response");return Response.failed(Failure.INVALID_RESPONSE);
        } finally {if(dispatched&&!usageRecorded)call.usage(Map.of(),false,"missing_usage",null);}
    }
}
