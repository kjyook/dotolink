package com.pinpop.community.api;

import com.pinpop.community.application.port.in.CommunityAccessUseCase;
import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunityPlaceImageUseCase;
import com.pinpop.community.application.port.in.CommunityPostUseCase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Members-only place stories under {@code /api/v1/community}. Every response is {@code no-store}. */
@RestController
@RequestMapping("/api/v1/community")
public final class CommunityController {
    static final int IMAGE_STREAMS = 16;
    static final long IMAGE_DEADLINE_NANOS = 5_000_000_000L;
    static final int IMAGE_MIN_BYTES = 12;
    static final int IMAGE_MAX_BYTES = 1_048_576;
    static final int IMAGE_CHUNK = 16_384;
    private final ObjectProvider<CommunityPostUseCase> posts;
    private final ObjectProvider<CommunityPlaceImageUseCase> images;
    private final Semaphore streams = new Semaphore(IMAGE_STREAMS);

    public CommunityController(ObjectProvider<CommunityPostUseCase> posts, ObjectProvider<CommunityPlaceImageUseCase> images) {
        this.posts = posts; this.images = images;
    }

    @GetMapping("/posts") public ResponseEntity<byte[]> feed(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID viewer = owner(authentication);
            var posts = posts();
            var query = CommunityRequestDecoder.query(request, Set.of("topic", "cursor"));
            return CommunityWire.json(CommunityWire.feed(posts.feed(viewer, query.get("topic"), query.get("cursor"))));
        });
    }

    @PostMapping("/posts") public ResponseEntity<byte[]> create(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var posts = posts();
            var create = CommunityRequestDecoder.create(request);
            return CommunityWire.stored(posts.create(owner, create.requestId(), create.topic(), create.body(), create.cardIds()));
        });
    }

    @GetMapping("/posts/{postId}") public ResponseEntity<byte[]> detail(@PathVariable String postId, HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID viewer = owner(authentication);
            var posts = posts();
            UUID id = CommunityRequestDecoder.uuid(postId);
            CommunityRequestDecoder.empty(request);
            return CommunityWire.json(CommunityWire.detail(posts.detail(viewer, id)));
        });
    }

    @PutMapping("/posts/{postId}") public ResponseEntity<byte[]> update(@PathVariable String postId, HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var posts = posts();
            UUID id = CommunityRequestDecoder.uuid(postId);
            var update = CommunityRequestDecoder.update(request);
            return CommunityWire.json(CommunityWire.detail(posts.update(owner, id, update.expectedRevision(), update.topic(), update.body())));
        });
    }

    @DeleteMapping("/posts/{postId}") public ResponseEntity<byte[]> delete(@PathVariable String postId, HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var posts = posts();
            UUID id = CommunityRequestDecoder.uuid(postId);
            CommunityRequestDecoder.empty(request);
            posts.delete(owner, id);
            return CommunityWire.noContent();
        });
    }

    @GetMapping("/attachable-places") public ResponseEntity<byte[]> attachable(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var posts = posts();
            var query = CommunityRequestDecoder.query(request, Set.of("cursor", "cardId"));
            if (query.containsKey("cardId")) {
                if (query.size() != 1) throw new CommunityRequestDecoder.Invalid(400);
                return CommunityWire.json(CommunityWire.attachable(posts.attachableCard(owner, CommunityRequestDecoder.uuid(query.get("cardId")))));
            }
            return CommunityWire.json(CommunityWire.attachable(posts.attachable(owner, query.get("cursor"))));
        });
    }

    @PostMapping("/posts/{postId}/places/{position}/save") public ResponseEntity<byte[]> save(@PathVariable String postId, @PathVariable String position,
            HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID viewer = owner(authentication);
            var posts = posts();
            UUID id = CommunityRequestDecoder.uuid(postId);
            int index = CommunityRequestDecoder.position(position);
            UUID requestId = CommunityRequestDecoder.requestOnly(request);
            return CommunityWire.json(CommunityWire.saved(posts.savePlace(viewer, id, index, requestId)));
        });
    }

    /**
     * Bounded transfer: at most 16 concurrent streams held through delivery, a 5 s budget, a 12 B–1 MiB WebP body, and
     * delivery stops at the earlier of the budget and the photo's display cutoff.
     */
    @GetMapping("/posts/{postId}/places/{position}/image") public ResponseEntity<byte[]> image(@PathVariable String postId, @PathVariable String position,
            HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID viewer = owner(authentication);
            var useCase = images();
            UUID id = CommunityRequestDecoder.uuid(postId);
            int index = CommunityRequestDecoder.position(position);
            CommunityRequestDecoder.empty(request);
            if (request.getHeader("Range") != null) throw new CommunityRequestDecoder.Invalid(400);
            if (!streams.tryAcquire()) throw new CommunityFailure(CommunityFailure.Code.RATE_LIMITED, 1);
            try {
                long end = System.nanoTime() + IMAGE_DEADLINE_NANOS;
                var image = useCase.image(viewer, id, index, end).orElseThrow(() -> new CommunityFailure(CommunityFailure.Code.PLACE_NOT_FOUND));
                byte[] bytes = image.webp();
                if (bytes.length < IMAGE_MIN_BYTES || bytes.length > IMAGE_MAX_BYTES) throw new CommunityFailure(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE);
                long deliveryEnd = image.displayUntil() == null ? end
                    : Math.min(end, System.nanoTime() + Math.max(0, java.time.Duration.between(java.time.Instant.now(), image.displayUntil()).toNanos()));
                if (System.nanoTime() >= deliveryEnd) throw new CommunityFailure(CommunityFailure.Code.PLACE_NOT_FOUND);
                response.setStatus(200);
                response.setContentType("image/webp");
                response.setContentLength(bytes.length);
                response.setHeader("Cache-Control", "private, no-store");
                response.setHeader("Vary", "Authorization, Cookie");
                response.setHeader("X-Content-Type-Options", "nosniff");
                deliver(response, bytes, deliveryEnd);
                return null;
            } finally { streams.release(); }
        });
    }

    /** Writes in 16 KiB chunks and abandons the transfer (short body) once the delivery cutoff passes. */
    private static void deliver(HttpServletResponse response, byte[] bytes, long deliveryEnd) {
        try {
            var output = response.getOutputStream();
            for (int offset = 0; offset < bytes.length; offset += IMAGE_CHUNK) {
                if (System.nanoTime() >= deliveryEnd) throw new IOException("image delivery cutoff");
                output.write(bytes, offset, Math.min(IMAGE_CHUNK, bytes.length - offset));
                output.flush();
            }
        } catch (IOException abandoned) { throw new DeliveryAbandoned(); }
    }

    /** The response is already committed; nothing more may be written. */
    private static final class DeliveryAbandoned extends RuntimeException {
        DeliveryAbandoned() { super("image delivery abandoned", null, false, false); }
    }

    /**
     * The available use case; checked before any request decoding so a closed community always answers 503. A missing use case
     * means the composition was never registered (a closed gate).
     */
    private CommunityPostUseCase posts() {
        var useCase = posts.getIfAvailable();
        if (useCase == null) throw new CommunityFailure(CommunityFailure.Code.COMMUNITY_UNAVAILABLE);
        useCase.requireAvailable();
        return useCase;
    }

    private CommunityPlaceImageUseCase images() {
        var useCase = images.getIfAvailable();
        if (useCase == null) throw new CommunityFailure(CommunityFailure.Code.COMMUNITY_UNAVAILABLE);
        useCase.requireAvailable();
        return useCase;
    }

    private static UUID owner(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated() || !(authentication.getPrincipal() instanceof UUID owner))
            throw new CommunityAccessUseCase.Denied(CommunityAccessUseCase.Code.AUTH_ACCESS_MISSING);
        return owner;
    }

    private static ResponseEntity<byte[]> execute(HttpServletResponse response, Supplier<ResponseEntity<byte[]>> action) throws IOException {
        try { return action.get(); }
        catch (CommunityAccessUseCase.Denied denied) { CommunityAuthenticationFilter.problem(response, denied.code()); return null; }
        catch (DeliveryAbandoned abandoned) { return null; }
        catch (CommunityRequestDecoder.Invalid invalid) {
            return CommunityWire.failure(new CommunityFailure(invalid.status == 413 ? CommunityFailure.Code.REQUEST_TOO_LARGE : CommunityFailure.Code.INVALID_REQUEST));
        }
        catch (CommunityFailure failure) { return CommunityWire.failure(failure); }
        catch (RuntimeException unavailable) { return CommunityWire.failure(new CommunityFailure(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE)); }
    }
}
