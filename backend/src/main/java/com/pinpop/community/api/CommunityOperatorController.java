package com.pinpop.community.api;

import com.pinpop.community.application.port.in.CommunityOperatorUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/**
 * Operator review under {@code /api/v1/ops/community} on the existing Web operations chain (cookie session and CSRF). The
 * routes exist only while the community and the support operations setting are on; otherwise 404 NOT_FOUND.
 */
@RestController
@RequestMapping("/api/v1/ops/community")
public final class CommunityOperatorController {
    static final String KEY_PATTERN = "support-v1\\.[0-9]{13}\\.[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The authenticated operator session's user, or null. */
    public interface Actor { UUID current(); }

    private final ObjectProvider<CommunityOperatorUseCase> operators;
    private final Actor actor;

    public CommunityOperatorController(ObjectProvider<CommunityOperatorUseCase> operators, Actor actor) { this.operators = operators; this.actor = actor; }

    @GetMapping("/reports") public ResponseEntity<byte[]> reports(HttpServletRequest request) {
        return execute(() -> {
            var useCase = operators();
            var query = CommunityRequestDecoder.query(request, Set.of("cursor"));
            var queue = useCase.reports(actor.current(), query.get("cursor"));
            return json(200, ordered("schemaVersion", "community-board.v1", "serverTime", queue.serverTime().toString(),
                "items", queue.items().stream().map(item -> ordered("targetKind", item.targetKind(), "targetId", item.targetId().toString(),
                    "state", item.state(), "reportCount", item.reportCount(), "reasons", new java.util.TreeMap<>(item.reasons()),
                    "lastReportedAt", item.lastReportedAt().toString(), "snapshot", item.snapshot(), "authorDisplayName", item.authorDisplayName())).toList(),
                "nextCursor", queue.nextCursor()));
        });
    }

    @PostMapping("/moderations") public ResponseEntity<byte[]> moderate(HttpServletRequest request) {
        return execute(() -> {
            var useCase = operators();
            var keys = Collections.list(request.getHeaders("Idempotency-Key"));
            if (keys.size() != 1 || !keys.getFirst().matches(KEY_PATTERN))
                throw new CommunityOperatorUseCase.Failure(CommunityOperatorUseCase.Failure.Code.INVALID_IDEMPOTENCY_KEY);
            String key = keys.getFirst();
            long issued = Long.parseLong(key.substring(11, 24));
            if (issued > System.currentTimeMillis() + 120_000)
                throw new CommunityOperatorUseCase.Failure(CommunityOperatorUseCase.Failure.Code.INVALID_IDEMPOTENCY_KEY);
            var decision = CommunityRequestDecoder.moderation(request);
            CommunityOperatorUseCase.Action action;
            try { action = CommunityOperatorUseCase.Action.valueOf(decision.action()); }
            catch (IllegalArgumentException invalid) { throw new CommunityRequestDecoder.Invalid(400); }
            useCase.moderate(actor.current(), UUID.fromString(key.substring(25)), decision.targetKind(), decision.targetId(), action);
            return ResponseEntity.status(204).header("Cache-Control", "no-store").header("Referrer-Policy", "no-referrer").build();
        });
    }

    private CommunityOperatorUseCase operators() {
        var useCase = operators.getIfAvailable();
        if (useCase == null) throw new CommunityOperatorUseCase.Failure(CommunityOperatorUseCase.Failure.Code.NOT_FOUND);
        useCase.requireAvailable();
        return useCase;
    }

    private static ResponseEntity<byte[]> execute(Supplier<ResponseEntity<byte[]>> action) {
        try { return action.get(); }
        catch (CommunityOperatorUseCase.Failure failure) { return problem(failure.code()); }
        catch (CommunityRequestDecoder.Invalid invalid) { return problem(CommunityOperatorUseCase.Failure.Code.INVALID_REQUEST); }
        catch (RuntimeException unavailable) { return problem(CommunityOperatorUseCase.Failure.Code.TEMPORARILY_UNAVAILABLE); }
    }

    private static ResponseEntity<byte[]> problem(CommunityOperatorUseCase.Failure.Code code) {
        return json(code.status(), ordered("code", code.name(), "retryable", code == CommunityOperatorUseCase.Failure.Code.TEMPORARILY_UNAVAILABLE));
    }

    private static ResponseEntity<byte[]> json(int status, Map<String, Object> body) {
        byte[] bytes = JSON.writeValueAsBytes(body);
        return ResponseEntity.status(status).header("Cache-Control", "no-store").header("Referrer-Policy", "no-referrer")
            .header("Content-Type", "application/json").contentLength(bytes.length).body(bytes);
    }

    private static Map<String, Object> ordered(Object... pairs) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return map;
    }
}
