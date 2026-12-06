package com.pinpop.petcompanion.api;

import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase.Code;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase.Rejected;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Native Bearer pet API. Every response is {@code no-store}; error bodies are the closed {@code PET_ERROR_POLICY} union. */
@RestController
public final class PetCompanionController {
    public static final String QUOTA = "/api/v1/pet/quota";
    public static final String INTERPRETATIONS = "/api/v1/pet/interpretations";

    private final ObjectProvider<PetInterpretationUseCase> useCases;
    private final PetIdentity identity;
    private final Clock clock;

    public PetCompanionController(ObjectProvider<PetInterpretationUseCase> useCases, PetIdentity identity, Clock clock) {
        this.useCases = useCases;
        this.identity = identity;
        this.clock = clock;
    }

    @GetMapping(QUOTA)
    public ResponseEntity<byte[]> quota(HttpServletRequest request, Authentication authentication) {
        try {
            return ok(service().quota(owner(authentication), () -> {
                if (request.getQueryString() != null) throw new Rejected(Code.INVALID_REQUEST);
            }));
        } catch (Rejected rejected) {
            return error(rejected);
        } catch (RuntimeException unavailable) {
            return error(new Rejected(Code.PET_UNAVAILABLE));
        }
    }

    @PostMapping(INTERPRETATIONS)
    public ResponseEntity<byte[]> interpret(HttpServletRequest request, Authentication authentication) {
        try {
            UUID owner = owner(authentication);
            var service = service();
            return ok(service.interpret(owner, () -> PetRequestDecoder.decode(request)));
        } catch (Rejected rejected) {
            return error(rejected);
        } catch (RuntimeException unavailable) {
            return error(new Rejected(Code.PET_UNAVAILABLE));
        }
    }

    private PetInterpretationUseCase service() {
        var service = useCases.getIfAvailable();
        if (service == null) throw new Rejected(Code.PET_UNAVAILABLE);
        return service;
    }

    private UUID owner(Authentication authentication) {
        UUID owner = authentication == null ? null : identity.owner(authentication.getPrincipal());
        if (owner == null) throw new Rejected(Code.PET_UNAVAILABLE);
        return owner;
    }

    private static ResponseEntity<byte[]> ok(byte[] body) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).header("Cache-Control", "no-store")
            .header("Vary", "Authorization").body(body);
    }

    private ResponseEntity<byte[]> error(Rejected rejected) {
        Code code = rejected.code();
        String extra = switch (code) {
            case INSUFFICIENT_ACORNS -> ",\"balance\":" + rejected.balance() + ",\"price\":10";
            case PET_DAILY_LIMIT -> ",\"resetsAt\":\"" + rejected.resetsAt() + "\"";
            default -> "";
        };
        byte[] body = ("{\"code\":\"" + code.name() + "\",\"retryable\":" + code.retryable() + extra + "}").getBytes(StandardCharsets.UTF_8);
        var response = ResponseEntity.status(code.status()).contentType(MediaType.APPLICATION_JSON)
            .header("Cache-Control", "no-store").header("Vary", "Authorization");
        if (code == Code.PET_DAILY_LIMIT) response.header("Retry-After", Long.toString(retryAfter(rejected.resetsAt())));
        return response.body(body);
    }

    private long retryAfter(Instant resetsAt) {
        long seconds = Duration.between(clock.instant(), resetsAt).toSeconds();
        return Math.max(1, Math.min(seconds + 1, 86_400));
    }
}
