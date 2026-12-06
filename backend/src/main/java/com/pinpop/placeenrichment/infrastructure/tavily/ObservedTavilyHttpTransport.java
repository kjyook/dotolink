package com.pinpop.placeenrichment.infrastructure.tavily;

import com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Observes actual sends only. It never reads discarded error bodies or replays checkpoint counts. */
public final class ObservedTavilyHttpTransport implements TavilyHttpTransport {
    private final TavilyHttpTransport delegate;
    private final ProviderUsageObserver observer;
    public ObservedTavilyHttpTransport(TavilyHttpTransport delegate,ProviderUsageObserver observer) {
        this.delegate=delegate;this.observer=ProviderUsageObserver.safe(observer);

    }
    ProviderUsageObserver observer() { return observer; }
    @Override public TavilyBoundedResponse send(HttpRequest request,int cap)
            throws IOException,InterruptedException,TavilyResponseTooLargeException,TavilyTransportProtocolException {
        String path=request.uri().getPath();
        String op=path.equals("/search") ? "search" : path.equals("/extract") ? "extract"
                : path.equals("/research") && request.method().equals("POST") ? "research_create"
                : path.matches("/research/[A-Za-z0-9_-]{1,128}") && request.method().equals("GET") ? "research_poll" : null;
        if(op==null) return delegate.send(request,cap);
        ProviderUsageObserver.Call call=observer.open(op,"none");
        boolean billable=op.equals("search") || op.equals("extract");
        call.dispatched();
        try {
            TavilyBoundedResponse response=delegate.send(request,cap);
            boolean accepted=op.equals("research_create") ? response.statusCode()==200 || response.statusCode()==201
                    : op.equals("research_poll") ? response.statusCode()==200 || response.statusCode()==202 : response.statusCode()==200;
            if(!accepted) call.result("http_error");
            if(billable) {
                BigDecimal credits=accepted ? credits(response.body()) : null;
                call.usage(credits==null ? Map.of() : Map.of("credit",credits),credits!=null,null,null);
            }
            return new TavilyBoundedResponse(response.statusCode(),response.headers(),response.body(),call);
        } catch(HttpTimeoutException timeout) { failed(call,billable,"timeout");throw timeout;
        } catch(InterruptedException cancelled) { failed(call,billable,"cancelled");throw cancelled;
        } catch(TavilyResponseTooLargeException | TavilyTransportProtocolException invalid) { failed(call,billable,"invalid_response");throw invalid;
        } catch(IOException | RuntimeException failed) { failed(call,billable,"transport_error");throw failed; }
    }
    private static void failed(ProviderUsageObserver.Call call,boolean billable,String outcome) {
        call.result(outcome);if(billable) call.usage(Map.of(),false,null,null);
    }
    static BigDecimal credits(byte[] body) {
        try {
            var json=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
            JsonNode value;
            try(var parser=json.createParser(body)) { value=json.readTree(parser);if(parser.nextToken()!=null) return null; }
            return value==null ? null : credits(value);
        } catch(RuntimeException ignored) { return null; }
    }
    static BigDecimal credits(JsonNode root) {
        try { JsonNode value=root.path("usage").get("credits");
            if(value==null || !value.isNumber()) return null;
            BigDecimal credits=value.decimalValue();return credits.signum()>=0 && Double.isFinite(credits.doubleValue()) ? credits : null;
        } catch(RuntimeException ignored) { return null; }
    }
    @Override public void close() { delegate.close(); }
}
