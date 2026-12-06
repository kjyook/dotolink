package com.pinpop.savedplacecard.api.query.imagesv1;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryPlaceImagesUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;

/** Authentication runs before this bounded decoder. All private outcomes are no-store. */
@RestController
public final class PlaceImageBatchController {
    public static final String PATH = "/api/v2/saved-place-card-images/query";
    private static final int REQUEST_BYTES = 4096, RESPONSE_BYTES = 131072;
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(4).maxStringLength(128).build()).build()).build();
    private final QueryPlaceImagesUseCase queries;
    private final com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryNeutralPlaceImagesUseCase neutral;
    public PlaceImageBatchController(QueryPlaceImagesUseCase queries) {
        this(queries,(com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryNeutralPlaceImagesUseCase)null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public PlaceImageBatchController(QueryPlaceImagesUseCase queries,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryNeutralPlaceImagesUseCase> neutral) {
        this(queries,neutral.getIfAvailable());
    }
    public PlaceImageBatchController(QueryPlaceImagesUseCase queries,
            com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryNeutralPlaceImagesUseCase neutral) {
        this.queries=queries;this.neutral=neutral;
    }

    @PostMapping(PATH)
    public ResponseEntity<byte[]> query(HttpServletRequest request, Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof PlaceImageBatch.Principal principal))
            return problem(503, "PLACE_IMAGES_UNAVAILABLE");
        try {
            var contract=com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.parse(Collections.list(request.getHeaders(com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NAME)));
            if(contract==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.MALFORMED||contract==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.UNSUPPORTED)return problem(400,"PLACE_CONTRACT_INVALID");
            boolean opted=contract==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NEUTRAL_V2;
            var input=new PlaceImageBatch.Query(principal.userId(),decode(request));
            if(neutral!=null){
                var resolved=neutral.query(input,opted);
                if(resolved instanceof com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryNeutralPlaceImagesUseCase.Found found){
                    byte[] body=JSON.writeValueAsBytes(Map.of("schemaVersion","pinpop-place-images.v2","dataEpoch",found.dataEpoch(),"items",found.items()));
                    return body.length>RESPONSE_BYTES?problem(503,"PLACE_IMAGES_UNAVAILABLE"):response(200,"application/json",body);
                }
                if(resolved instanceof com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryNeutralPlaceImagesUseCase.Rejected rejected)return switch(rejected){
                    case NOT_FOUND->problem(404,"PLACE_IMAGES_NOT_FOUND");
                    case CONTRACT_REQUIRED->problem(409,"PLACE_CONTRACT_REQUIRED");
                    case CONTRACT_RETIRED->problem(410,"PLACE_CONTRACT_RETIRED");
                    case EPOCH_CHANGED->problem(410,"PLACE_DATA_EPOCH_CHANGED");
                    case RIGHTS_UNAVAILABLE->problem(503,"PLACE_DATA_RIGHTS_UNAVAILABLE");
                    case UNAVAILABLE->problem(503,"PLACE_IMAGES_UNAVAILABLE");
                };
            }else if(opted)return problem(503,"PLACE_IMAGES_UNAVAILABLE");
            var result = queries.query(input);
            if (result == PlaceImageBatch.Rejected.NOT_FOUND) return problem(404, "PLACE_IMAGES_NOT_FOUND");
            if (!(result instanceof PlaceImageBatch.Found found)) return problem(503, "PLACE_IMAGES_UNAVAILABLE");
            byte[] body = JSON.writeValueAsBytes(Map.of("schemaVersion", PlaceImageBatch.SCHEMA, "items", found.items()));
            if (body.length > RESPONSE_BYTES) return problem(503, "PLACE_IMAGES_UNAVAILABLE");
            return response(200, "application/json", body);
        } catch (Rejected failure) { return problem(failure.status, failure.code); }
        catch (RuntimeException failure) { return problem(503, "PLACE_IMAGES_UNAVAILABLE"); }
    }
    private static List<UUID> decode(HttpServletRequest request) {
        if (request.getQueryString() != null) throw new Rejected(400, "PLACE_IMAGES_QUERY_INVALID");
        var types = Collections.list(request.getHeaders("Content-Type"));
        if (types.size() != 1 || !types.getFirst().matches("(?i)application/json(?:;\\s*charset=utf-8)?")
                || request.getHeader("Content-Encoding") != null) throw new Rejected(415, "PLACE_IMAGES_UNSUPPORTED_MEDIA_TYPE");
        if (request.getContentLengthLong() > REQUEST_BYTES) throw new Rejected(413, "PLACE_IMAGES_REQUEST_TOO_LARGE");
        try {
            byte[] bytes = request.getInputStream().readNBytes(REQUEST_BYTES + 1);
            if (bytes.length > REQUEST_BYTES) throw new Rejected(413, "PLACE_IMAGES_REQUEST_TOO_LARGE");
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            if (text.startsWith("\ufeff")) throw new IllegalArgumentException();
            try (var parser = JSON.tokenStreamFactory().createParser(text)) {
                var node = JSON.readTree(parser);
                if (node == null || !node.isObject() || node.size() != 1 || !node.has("cardIds")
                        || parser.nextToken() != null) throw new IllegalArgumentException();
                var array = node.get("cardIds");
                if (!array.isArray() || array.size() < 1 || array.size() > PlaceImageBatch.MAX_CARDS) throw new IllegalArgumentException();
                List<UUID> ids = new ArrayList<>();
                for (var item : array) {
                    if (!item.isString() || !item.stringValue().matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
                        throw new IllegalArgumentException();
                    ids.add(UUID.fromString(item.stringValue()));
                }
                if (ids.stream().distinct().count() != ids.size()) throw new IllegalArgumentException();
                return List.copyOf(ids);
            }
        } catch (Rejected failure) { throw failure; }
        catch (RuntimeException | java.io.IOException failure) { throw new Rejected(400, "PLACE_IMAGES_QUERY_INVALID"); }
    }
    private static ResponseEntity<byte[]> problem(int status, String code) {
        return HttpOutcomeResponse.of(response(status, "application/problem+json", JSON.writeValueAsBytes(Map.of(
                "type", "https://pinpop.example/problems/place-images", "title", "Place image query failed",
                "status", status, "code", code, "retryable", status == 503))), switch (code) {
            case "PLACE_CONTRACT_INVALID", "PLACE_IMAGES_NOT_FOUND", "PLACE_CONTRACT_REQUIRED", "PLACE_CONTRACT_RETIRED",
                "PLACE_DATA_EPOCH_CHANGED", "PLACE_IMAGES_QUERY_INVALID", "PLACE_IMAGES_REQUEST_TOO_LARGE", "PLACE_IMAGES_UNSUPPORTED_MEDIA_TYPE" -> HttpOutcome.Result.EXCLUDED;
            default -> HttpOutcome.Result.BAD;
        });
    }
    private static ResponseEntity<byte[]> response(int status, String type, byte[] body) {
        return ResponseEntity.status(status).header("Content-Type", type).header("Cache-Control", "no-store")
                .header("Pragma", "no-cache").header("X-Content-Type-Options", "nosniff").body(body);
    }
    private static final class Rejected extends RuntimeException {
        final int status; final String code;
        Rejected(int status, String code) { super(code, null, false, false); this.status = status; this.code = code; }
    }
}
