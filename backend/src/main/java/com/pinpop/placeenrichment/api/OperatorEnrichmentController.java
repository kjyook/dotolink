package com.pinpop.placeenrichment.api;

import static com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.*;

import com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
public final class OperatorEnrichmentController {
    public static final String PLACES="/api/v1/ops/places";
    public static final String RETRIES="/api/v1/ops/place-enrichment-retries";
    private static final String V5="[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final String V4="[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final Set<String> FILTERS=Set.of("status","q","retryableOnly","updatedFrom","updatedTo","limit","cursor");
    private static final JsonMapper JSON=JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(5).maxStringLength(128).build())
            .build()).build();

    @FunctionalInterface public interface Actor { UUID current(); }
    private final ObjectProvider<OperatorEnrichmentUseCase> operations;
    private final Actor principal;

    public OperatorEnrichmentController(ObjectProvider<OperatorEnrichmentUseCase> operations, Actor principal) {
        this.operations=operations;
        this.principal=principal;
    }

    @GetMapping(PLACES)
    public Callable<ResponseEntity<byte[]>> list(HttpServletRequest request) {
        UUID actor=actor();
        var service=service();
        var filters=filters(request);
        return ()->response(200,service.list(actor,filters));
    }

    @GetMapping(PLACES+"/{publicPlaceId}/enrichment")
    public Callable<ResponseEntity<byte[]>> detail(@PathVariable String publicPlaceId,HttpServletRequest request) {
        UUID actor=actor();
        var service=service();
        requireNoQuery(request);
        UUID place=parseUuid(publicPlaceId,V5);
        return ()->response(200,service.detail(actor,place));
    }

    @PostMapping(RETRIES)
    public Callable<ResponseEntity<byte[]>> submit(HttpServletRequest request) {
        UUID actor=actor();
        var service=service();
        // An authenticated but unauthorized operator must not read any request body.
        service.authorizeSubmission(actor);
        requireNoQuery(request);
        var keys=Collections.list(request.getHeaders("Idempotency-Key"));
        if (keys.size()!=1 || !keys.getFirst().matches("ops-enrich-v1\\.[0-9]{13}\\."+V4)) throw new Rejected(Failure.INVALID_KEY);
        List<Selection> selections=body(request);
        return ()->response(200,service.submit(actor,keys.getFirst(),selections));
    }

    @GetMapping(RETRIES+"/{batchId}")
    public Callable<ResponseEntity<byte[]>> batch(@PathVariable String batchId,HttpServletRequest request) {
        UUID actor=actor();
        var service=service();
        requireNoQuery(request);
        UUID id=parseUuid(batchId,V4);
        return ()->response(200,service.batch(actor,id));
    }

    public static int pageBytes(Page value) { return JSON.writeValueAsBytes(value).length; }

    private static Filters filters(HttpServletRequest request) {
        if (request.getQueryString()!=null && request.getQueryString().length()>4096) throw invalid();
        Map<String,String[]> parameters=request.getParameterMap();
        if (!FILTERS.containsAll(parameters.keySet()) || parameters.values().stream().anyMatch(values->values.length!=1)) throw invalid();
        try {
            String rawLimit=request.getParameter("limit");
            if (rawLimit!=null && !rawLimit.matches("[1-9][0-9]?")) throw invalid();
            String rawFilter=request.getParameter("status");
            String rawRetryable=request.getParameter("retryableOnly");
            if (rawRetryable!=null && !Set.of("true","false").contains(rawRetryable)) throw invalid();
            return new Filters(rawFilter==null?Filter.ALL:Filter.valueOf(rawFilter),request.getParameter("q"),
                    "true".equals(rawRetryable),date(request.getParameter("updatedFrom")),date(request.getParameter("updatedTo")),
                    rawLimit==null?PAGE_LIMIT:Integer.parseInt(rawLimit),request.getParameter("cursor"));
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            throw invalid();
        }
    }

    private static Instant date(String value) {
        if (value==null) return null;
        if (value.length()>35 || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?Z")) throw invalid();
        return Instant.parse(value);
    }

    private static List<Selection> body(HttpServletRequest request) {
        var types=Collections.list(request.getHeaders("Content-Type"));
        if (request.getHeader("Content-Encoding")!=null || types.size()!=1
                || !types.getFirst().matches("(?i)application/json(?:; ?charset=utf-8)?")) throw invalid();
        if (request.getContentLengthLong()>REQUEST_BYTES) throw new WireFailure(413,"REQUEST_TOO_LARGE");
        try {
            byte[] bytes=request.getInputStream().readNBytes(REQUEST_BYTES+1);
            if (bytes.length>REQUEST_BYTES) throw new WireFailure(413,"REQUEST_TOO_LARGE");
            var text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            try (var parser=JSON.createParser(text)) {
                JsonNode root=JSON.readTree(parser);
                if (!exact(root,"selections") || parser.nextToken()!=null) throw invalid();
                var rows=root.get("selections");
                if (!rows.isArray() || rows.isEmpty() || rows.size()>BATCH_LIMIT) throw invalid();
                var selections=new ArrayList<Selection>();
                var seen=new java.util.HashSet<UUID>();
                for (var row:rows) {
                    if (!exact(row,"publicPlaceId","selectionVersion")) throw invalid();
                    UUID id=parseUuid(text(row,"publicPlaceId"),V5);
                    String version=text(row,"selectionVersion");
                    if (!version.matches("[0-9a-f]{64}") || !seen.add(id)) throw invalid();
                    selections.add(new Selection(id,version));
                }
                return List.copyOf(selections);
            }
        } catch (Rejected | WireFailure rejection) {
            throw rejection;
        } catch (IOException | RuntimeException malformed) {
            throw invalid();
        }
    }

    private static boolean exact(JsonNode value,String... keys) {
        return value!=null && value.isObject() && Set.copyOf(value.propertyNames()).equals(Set.of(keys));
    }

    private static String text(JsonNode node,String field) {
        var value=node.get(field);
        if (value==null || !value.isTextual()) throw invalid();
        return value.asText();
    }

    private static UUID parseUuid(String value,String pattern) {
        if (value==null || !value.matches(pattern)) throw invalid();
        return UUID.fromString(value);
    }

    private static void requireNoQuery(HttpServletRequest request) {
        if (request.getQueryString()!=null) throw invalid();
    }

    private OperatorEnrichmentUseCase service() {
        var value=operations.getIfAvailable();
        if (value==null) throw new Rejected(Failure.NOT_FOUND);
        return value;
    }

    private UUID actor() {
        UUID actor=principal.current();
        if (actor==null) throw new WireFailure(401,"AUTH_ACCESS_MISSING");
        return actor;
    }

    private static Rejected invalid() { return new Rejected(Failure.INVALID_REQUEST); }
    private static final class WireFailure extends RuntimeException {
        final int status;
        final String code;
        WireFailure(int status,String code) { super(code);this.status=status;this.code=code; }
    }
    private record Problem(int schemaVersion,String code,String field) {}

    @ExceptionHandler(Rejected.class)
    public ResponseEntity<byte[]> rejected(Rejected failure) {
        return switch (failure.failure()) {
            case FORBIDDEN -> problem(403,"OPERATOR_FORBIDDEN");
            case NOT_FOUND -> problem(404,"NOT_FOUND");
            case INVALID_REQUEST, INVALID_CURSOR, INVALID_KEY -> problem(400,failure.failure().name());
            case KEY_CONFLICT, KEY_EXPIRED -> problem(409,failure.failure().name());
            case UNAVAILABLE -> problem(503,"TEMPORARILY_UNAVAILABLE");
        };
    }

    @ExceptionHandler(WireFailure.class)
    public ResponseEntity<byte[]> malformed(WireFailure failure) { return problem(failure.status,failure.code); }
    private static ResponseEntity<byte[]> problem(int status,String code) { return response(status,new Problem(1,code,null)); }

    private static ResponseEntity<byte[]> response(int status,Object value) {
        byte[] bytes=JSON.writeValueAsBytes(value);
        if (bytes.length>RESPONSE_BYTES) throw new Rejected(Failure.UNAVAILABLE);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .header("Cache-Control","no-store").header("Referrer-Policy","no-referrer").body(bytes);
    }
}
