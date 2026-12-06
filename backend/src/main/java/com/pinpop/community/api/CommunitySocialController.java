package com.pinpop.community.api;

import com.pinpop.community.application.port.in.CommunityAccessUseCase;
import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunitySocialUseCase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Comments, reactions, BEST, reports and blocks under {@code /api/v1/community}. A closed community answers 503 before decoding. */
@RestController
@RequestMapping("/api/v1/community")
public final class CommunitySocialController {
    private final ObjectProvider<CommunitySocialUseCase> social;

    public CommunitySocialController(ObjectProvider<CommunitySocialUseCase> social) { this.social = social; }

    @GetMapping("/posts/{postId}/comments") public ResponseEntity<byte[]> comments(@PathVariable String postId, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID viewer = owner(authentication);
            var social = social();
            UUID id = CommunityRequestDecoder.uuid(postId);
            var query = CommunityRequestDecoder.query(request, Set.of("cursor"));
            return CommunityWire.json(CommunityWire.comments(social.comments(viewer, id, query.get("cursor"))));
        });
    }

    @PostMapping("/posts/{postId}/comments") public ResponseEntity<byte[]> createComment(@PathVariable String postId, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var social = social();
            UUID id = CommunityRequestDecoder.uuid(postId);
            var create = CommunityRequestDecoder.commentCreate(request);
            return CommunityWire.stored(social.createComment(owner, id, create.requestId(), create.body()));
        });
    }

    @PutMapping("/comments/{commentId}") public ResponseEntity<byte[]> updateComment(@PathVariable String commentId, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var social = social();
            UUID id = CommunityRequestDecoder.uuid(commentId);
            var update = CommunityRequestDecoder.commentUpdate(request);
            return CommunityWire.json(CommunityWire.comment(social.updateComment(owner, id, update.expectedRevision(), update.body())));
        });
    }

    @DeleteMapping("/comments/{commentId}") public ResponseEntity<byte[]> deleteComment(@PathVariable String commentId, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var social = social();
            UUID id = CommunityRequestDecoder.uuid(commentId);
            CommunityRequestDecoder.empty(request);
            social.deleteComment(owner, id);
            return CommunityWire.noContent();
        });
    }

    @PutMapping("/posts/{postId}/reactions/{kind}") public ResponseEntity<byte[]> react(@PathVariable String postId, @PathVariable String kind,
            HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return reaction(postId, kind, true, request, response, authentication);
    }

    @DeleteMapping("/posts/{postId}/reactions/{kind}") public ResponseEntity<byte[]> unreact(@PathVariable String postId, @PathVariable String kind,
            HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return reaction(postId, kind, false, request, response, authentication);
    }

    @GetMapping("/best") public ResponseEntity<byte[]> best(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID viewer = owner(authentication);
            var social = social();
            CommunityRequestDecoder.empty(request);
            return CommunityWire.json(CommunityWire.best(social.best(viewer)));
        });
    }

    @PostMapping("/reports") public ResponseEntity<byte[]> report(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID reporter = owner(authentication);
            var social = social();
            var report = CommunityRequestDecoder.report(request);
            social.report(reporter, parse(CommunitySocialUseCase.TargetKind.class, report.targetKind()), report.postId(), report.commentId(),
                parse(CommunitySocialUseCase.Reason.class, report.reason()));
            return CommunityWire.noContent();
        });
    }

    @PostMapping("/blocks") public ResponseEntity<byte[]> block(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var social = social();
            var target = CommunityRequestDecoder.target(request);
            return CommunityWire.json(CommunityWire.blocked(social.block(owner, target.postId(), target.commentId())));
        });
    }

    @GetMapping("/blocks") public ResponseEntity<byte[]> blocks(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var social = social();
            var query = CommunityRequestDecoder.query(request, Set.of("cursor"));
            return CommunityWire.json(CommunityWire.blocks(social.blocks(owner, query.get("cursor"))));
        });
    }

    @DeleteMapping("/blocks/{blockId}") public ResponseEntity<byte[]> unblock(@PathVariable String blockId, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID owner = owner(authentication);
            var social = social();
            UUID id = CommunityRequestDecoder.uuid(blockId);
            CommunityRequestDecoder.empty(request);
            social.unblock(owner, id);
            return CommunityWire.noContent();
        });
    }

    private ResponseEntity<byte[]> reaction(String postId, String kind, boolean on, HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        return execute(response, () -> {
            UUID viewer = owner(authentication);
            var social = social();
            UUID id = CommunityRequestDecoder.uuid(postId);
            var parsed = parse(CommunitySocialUseCase.Kind.class, kind);
            CommunityRequestDecoder.empty(request);
            return CommunityWire.json(CommunityWire.reactions(social.react(viewer, id, parsed, on)));
        });
    }

    private CommunitySocialUseCase social() {
        var useCase = social.getIfAvailable();
        if (useCase == null) throw new CommunityFailure(CommunityFailure.Code.COMMUNITY_UNAVAILABLE);
        useCase.requireAvailable();
        return useCase;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        for (var constant : type.getEnumConstants()) if (constant.name().equals(value)) return constant;
        throw new CommunityRequestDecoder.Invalid(400);
    }

    private static UUID owner(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated() || !(authentication.getPrincipal() instanceof UUID owner))
            throw new CommunityAccessUseCase.Denied(CommunityAccessUseCase.Code.AUTH_ACCESS_MISSING);
        return owner;
    }

    private static ResponseEntity<byte[]> execute(HttpServletResponse response, Supplier<ResponseEntity<byte[]>> action) throws IOException {
        try { return action.get(); }
        catch (CommunityAccessUseCase.Denied denied) { CommunityAuthenticationFilter.problem(response, denied.code()); return null; }
        catch (CommunityRequestDecoder.Invalid invalid) {
            return CommunityWire.failure(new CommunityFailure(invalid.status == 413 ? CommunityFailure.Code.REQUEST_TOO_LARGE : CommunityFailure.Code.INVALID_REQUEST));
        }
        catch (CommunityFailure failure) { return CommunityWire.failure(failure); }
        catch (RuntimeException unavailable) { return CommunityWire.failure(new CommunityFailure(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE)); }
    }
}
