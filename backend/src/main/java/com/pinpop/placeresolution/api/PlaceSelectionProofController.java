package com.pinpop.placeresolution.api;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.placeresolution.application.port.in.PlaceSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceSelectionProofAdmission;
import com.pinpop.placeresolution.application.port.in.ValidatePlaceResolutionUrlUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;
import tools.jackson.databind.JsonNode;

@RestController
public final class PlaceSelectionProofController {
    private static final Logger LOGGER = LoggerFactory.getLogger(PlaceSelectionProofController.class);
    private final PlaceSelectionProofUseCase proofs;
    private final PlaceSelectionProofAdmission admission;
    private final ValidatePlaceResolutionUrlUseCase urls;
    private final PlaceResolutionRequestBodyReader reader;
    public PlaceSelectionProofController(PlaceSelectionProofUseCase proofs, PlaceSelectionProofAdmission admission,
            ValidatePlaceResolutionUrlUseCase urls, PlaceResolutionRequestBodyReader reader) {
        this.proofs = proofs; this.admission = admission; this.urls = urls; this.reader = reader;
    }
    @PostMapping("/api/v2/place-selection-proofs")
    public WebAsyncTask<ResponseEntity<byte[]>> compose(HttpServletRequest request) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof RequestPrincipal principal)) throw new IllegalStateException("principal required");
        long deadline = System.nanoTime() + 3_000_000_000L;
        AtomicBoolean cancelled = new AtomicBoolean();
        WebAsyncTask<ResponseEntity<byte[]>> task = new WebAsyncTask<>(3000L,
                () -> process(request, principal.userId(), deadline, cancelled));
        task.onTimeout(() -> { cancelled.set(true); LOGGER.warn("place_selection_proof outcome=REJECTED reason=TIMEOUT"); return problem(503, "UNAVAILABLE", true); });
        task.onError(() -> { cancelled.set(true); LOGGER.warn("place_selection_proof outcome=REJECTED reason=ASYNC_ERROR"); return problem(503, "UNAVAILABLE", true); });
        task.onCompletion(() -> cancelled.set(true));
        return task;
    }
    private ResponseEntity<byte[]> process(HttpServletRequest request, UUID owner, long deadline, AtomicBoolean cancelled) {
        try (var lease = admission.acquire(owner)) {
            if (request.getContentLengthLong() > 524288) return problem(413, "REQUEST_TOO_LARGE", false);
            if (request.getContentType() == null) return problem(400, "REQUEST_INVALID", false);
            var type = MediaType.parseMediaType(request.getContentType());
            if (!"application".equalsIgnoreCase(type.getType()) || !"json".equalsIgnoreCase(type.getSubtype()))
                return problem(400, "REQUEST_INVALID", false);
            var read = reader.read(request.getInputStream(), request.getContentLengthLong(), 524288,
                    Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
            if (read instanceof PlaceResolutionRequestBodyReader.TooLarge) return problem(413, "REQUEST_TOO_LARGE", false);
            if (read instanceof PlaceResolutionRequestBodyReader.TimedOut) return problem(503, "UNAVAILABLE", true);
            if (!(read instanceof PlaceResolutionRequestBodyReader.Accepted accepted)) return problem(400, "REQUEST_INVALID", false);
            PlaceSelectionProofUseCase.Command command;
            try (var parser = PlaceResolutionJson.mapper().tokenStreamFactory().createParser(accepted.bytes())) {
                if (parser.nextToken() == null) return problem(400, "REQUEST_INVALID", false);
                var json = PlaceResolutionJson.mapper().readTree(parser);
                if (parser.nextToken() != null) return problem(400, "REQUEST_INVALID", false);
                command = decode(json, owner, deadline);
            } catch (RuntimeException invalid) { return problem(400, "REQUEST_INVALID", false); }
            if (cancelled.get() || System.nanoTime() >= deadline) return problem(503, "UNAVAILABLE", true);
            var result = proofs.compose(command);
            if (result instanceof PlaceSelectionProofUseCase.Rejected rejected) {
                LOGGER.warn("place_selection_proof outcome=REJECTED reason={} selections={} automatic={} manual={} base_proof_present={}",
                        rejected.code(), command.selections().size(), command.selections().stream().filter(value -> "AUTO".equals(value.origin())).count(),
                        command.selections().stream().filter(value -> "MANUAL".equals(value.origin())).count(), command.baseSaveProof() != null);
                return switch (rejected.code()) {
                case REQUEST_INVALID -> problem(400, "REQUEST_INVALID", false);
                case PROOF_INVALID -> problem(422, "PROOF_INVALID", false);
                case PROOF_EXPIRED -> problem(409, "PROOF_EXPIRED", false);
                case PAYLOAD_TOO_LARGE -> problem(413, "REQUEST_TOO_LARGE", false);
                case DUPLICATE_PROVIDER_SELECTION -> problem(422, "DUPLICATE_PROVIDER_SELECTION", false);
                case RATE_LIMITED -> problem(429, "CONCURRENCY_LIMITED", true);
                case UNAVAILABLE -> problem(503, "UNAVAILABLE", true);
                };
            }
            if (cancelled.get() || System.nanoTime() >= deadline) return problem(503, "UNAVAILABLE", true);
            var encoded = PlaceResolutionJson.serializeBounded(result, 163840);
            if (!(encoded instanceof PlaceResolutionJson.Serialized bytes)) return problem(413, "REQUEST_TOO_LARGE", false);
            LOGGER.info("place_selection_proof outcome=COMPOSED selections={} automatic={} manual={} base_proof_present={} response_bytes={}",
                    command.selections().size(), command.selections().stream().filter(value -> "AUTO".equals(value.origin())).count(),
                    command.selections().stream().filter(value -> "MANUAL".equals(value.origin())).count(), command.baseSaveProof() != null, bytes.bytes().length);
            return headers(200, MediaType.APPLICATION_JSON).body(bytes.bytes());
        } catch (PlaceSelectionProofAdmission.Rejected rejected) {
            LOGGER.warn("place_selection_proof outcome=REJECTED reason={}", rejected.capacity() ? "CAPACITY_UNAVAILABLE" : "CONCURRENCY_LIMITED");
            return problem(rejected.capacity() ? 503 : 429, rejected.capacity() ? "UNAVAILABLE" : "CONCURRENCY_LIMITED", true);
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            LOGGER.warn("place_selection_proof outcome=REJECTED reason=REQUEST_INVALID failure={}", invalid.getClass().getSimpleName());
            return problem(400, "REQUEST_INVALID", false);
        } catch (RuntimeException unavailable) {
            LOGGER.warn("place_selection_proof outcome=REJECTED reason=UNAVAILABLE failure={}", unavailable.getClass().getSimpleName());
            return problem(503, "UNAVAILABLE", true);
        }
    }
    private PlaceSelectionProofUseCase.Command decode(JsonNode json, UUID owner, long deadline) {
        if (!json.isObject() || json.size() != 4 || !json.has("url") || !json.has("baseSaveProof")
                || !json.has("manualSearchProofs") || !json.has("selections")) throw invalid();
        if (!json.get("url").isString()) throw invalid();
        var validated = urls.validate(json.get("url").stringValue());
        if (!(validated instanceof ValidatePlaceResolutionUrlUseCase.Accepted url)) throw invalid();
        String base = json.get("baseSaveProof").isNull() ? null : token(json.get("baseSaveProof"), 135168);
        var manual = json.get("manualSearchProofs");
        if (!manual.isArray() || manual.size() > 10) throw invalid();
        List<String> tokens = new ArrayList<>();
        for (var value : manual) tokens.add(token(value, 32768));
        var selections = json.get("selections");
        if (!selections.isArray() || selections.isEmpty() || selections.size() > 10) throw invalid();
        List<PlaceSelectionProofUseCase.Selection> selected = new ArrayList<>();
        for (var selection : selections) {
            if (!selection.isObject() || !selection.has("origin") || !selection.has("candidateId")
                    || selection.size() != (selection.has("sourceContext") ? 3 : 2)) throw invalid();
            String origin = token(selection.get("origin"), 6);
            if (!origin.equals("AUTO") && !origin.equals("MANUAL")) throw invalid();
            PlaceSelectionProofUseCase.SourceContext context = null;
            if (selection.has("sourceContext")) {
                if (!"MANUAL".equals(origin)) throw invalid();
                var c = selection.get("sourceContext");
                if (!c.isObject() || c.size() != 3 || !c.has("jobId") || !c.has("resultRevision") || !c.has("placeContextId")
                        || !c.get("resultRevision").isIntegralNumber() || !c.get("resultRevision").canConvertToLong()) throw invalid();
                String job = token(c.get("jobId"), 36);
                if (!job.matches("[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) throw invalid();
                context = new PlaceSelectionProofUseCase.SourceContext(UUID.fromString(job), c.get("resultRevision").longValue(), token(c.get("placeContextId"), 5));
            }
            selected.add(new PlaceSelectionProofUseCase.Selection(origin, token(selection.get("candidateId"), 80), context));
        }
        return new PlaceSelectionProofUseCase.Command(owner, url.normalizedUrl(), base, tokens, selected, deadline);
    }
    private static String token(JsonNode value, int limit) {
        if (!value.isString()) throw invalid();
        String text = value.stringValue();
        if (text.isEmpty() || text.length() > limit || !text.chars().allMatch(c -> c > 32 && c < 127)) throw invalid();
        return text;
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid selection request"); }
    private static ResponseEntity<byte[]> problem(int status, String code, boolean retryable) {
        var encoded = (PlaceResolutionJson.Serialized) PlaceResolutionJson.serializeBounded(new Problem(
                "https://pinpop.example/problems/saved-place-card", "Saved place card request failed", status,
                "SAVED_PLACE_CARD_" + code, retryable), 1024);
        var builder = headers(status, MediaType.APPLICATION_PROBLEM_JSON);
        if (status == 429) builder.header("Retry-After", "60");
        var outcome = switch (code) {
            case "REQUEST_INVALID", "REQUEST_TOO_LARGE", "PROOF_INVALID", "PROOF_EXPIRED",
                    "DUPLICATE_PROVIDER_SELECTION", "CONCURRENCY_LIMITED" ->
                com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.EXCLUDED;
            default -> com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.BAD;
        };
        return HttpOutcomeResponse.of(builder.body(encoded.bytes()), outcome);
    }
    private static ResponseEntity.BodyBuilder headers(int status, MediaType type) {
        return ResponseEntity.status(status).contentType(type).header("Cache-Control", "private, no-store")
                .header("X-Content-Type-Options", "nosniff");
    }
    private record Problem(String type, String title, int status, String code, boolean retryable) { }
}
