package com.pinpop.myhome.api;

import com.pinpop.myhome.application.port.in.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/me/home/playground")
public final class PlaygroundController {
    private final ObjectProvider<PlaygroundUseCase> games;
    private final ObjectProvider<PlaygroundRankingUseCase> rankings;

    public PlaygroundController(ObjectProvider<PlaygroundUseCase> games, ObjectProvider<PlaygroundRankingUseCase> rankings) {
        this.games = games; this.rankings = rankings;
    }

    @GetMapping public ResponseEntity<byte[]> state(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            PlaygroundRequestDecoder.empty(request);
            return PlaygroundWire.json(games().state(owner));
        });
    }

    @PostMapping("/scratch-tickets/open") public ResponseEntity<byte[]> open(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            return PlaygroundWire.stored(games().openScratch(owner, PlaygroundRequestDecoder.requestOnly(request)).representation());
        });
    }

    @PostMapping("/scratch-tickets/{ticketId}/reveal") public ResponseEntity<byte[]> reveal(@PathVariable String ticketId, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            UUID ticket = PlaygroundRequestDecoder.uuid(ticketId);
            PlaygroundRequestDecoder.empty(request);
            games().revealScratch(owner, ticket);
            return PlaygroundWire.noContent();
        });
    }

    @PostMapping("/acorn-ten/plays") public ResponseEntity<byte[]> start(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            return PlaygroundWire.stored(games().startTen(owner, PlaygroundRequestDecoder.requestOnly(request)).representation());
        });
    }

    @PostMapping("/acorn-ten/plays/{playId}/finish") public ResponseEntity<byte[]> finish(@PathVariable String playId, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            UUID play = PlaygroundRequestDecoder.uuid(playId);
            var finish = PlaygroundRequestDecoder.finish(request);
            return PlaygroundWire.stored(games().finishTen(owner, finish.requestId(), play, finish.moves()).representation());
        });
    }

    @PostMapping("/odd-even/rounds") public ResponseEntity<byte[]> round(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            var round = PlaygroundRequestDecoder.oddEven(request);
            return PlaygroundWire.stored(games().oddEvenRound(owner, round.requestId(), round.chainId(), round.stake(), round.guess()).representation());
        });
    }

    @PostMapping("/odd-even/chains/{chainId}/collect") public ResponseEntity<byte[]> collect(@PathVariable String chainId, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            UUID chain = PlaygroundRequestDecoder.uuid(chainId);
            return PlaygroundWire.stored(games().collect(owner, PlaygroundRequestDecoder.requestOnly(request), chain).representation());
        });
    }

    @GetMapping("/rankings") public ResponseEntity<byte[]> ranking(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            var board = PlaygroundRequestDecoder.board(request);
            var useCase = rankings.getIfAvailable();
            if (useCase == null) throw new PlaygroundFailure(PlaygroundFailure.Code.PLAYGROUND_UNAVAILABLE);
            return PlaygroundWire.json(useCase.ranking(owner, board));
        });
    }

    @PutMapping("/settings") public ResponseEntity<byte[]> settings(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            boolean visible = PlaygroundRequestDecoder.settings(request);
            return PlaygroundWire.json(Map.of("rankingVisible", games().rankingVisible(owner, visible)));
        });
    }

    @PostMapping("/league/celebrations/{weekKey}/ack") public ResponseEntity<byte[]> acknowledge(@PathVariable String weekKey, HttpServletRequest request,
            HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            var week = PlaygroundRequestDecoder.weekKey(weekKey);
            PlaygroundRequestDecoder.empty(request);
            games().acknowledgeCelebration(owner, week);
            return PlaygroundWire.noContent();
        });
    }

    private PlaygroundUseCase games() {
        var result = games.getIfAvailable();
        if (result == null) throw new PlaygroundFailure(PlaygroundFailure.Code.PLAYGROUND_UNAVAILABLE);
        return result;
    }

    private static UUID owner(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated() || !(authentication.getPrincipal() instanceof UUID owner))
            throw new MyHomeAccessUseCase.Denied(MyHomeAccessUseCase.Code.AUTH_ACCESS_MISSING);
        return owner;
    }

    private static ResponseEntity<byte[]> execute(HttpServletRequest request, HttpServletResponse response, Supplier<ResponseEntity<byte[]>> action) throws IOException {
        try { return action.get(); }
        catch (MyHomeAccessUseCase.Denied denied) { MyHomeAuthenticationFilter.problem(request, response, denied.code()); return null; }
        catch (PlaygroundRequestDecoder.Invalid invalid) {
            return PlaygroundWire.failure(new PlaygroundFailure(invalid.status == 413 ? PlaygroundFailure.Code.REQUEST_TOO_LARGE : PlaygroundFailure.Code.INVALID_REQUEST));
        }
        catch (PlaygroundFailure failure) { return PlaygroundWire.failure(failure); }
        catch (MyHomeFailure failure) {
            return PlaygroundWire.failure(new PlaygroundFailure(failure.code() == MyHomeFailure.Code.ACTIVITY_SYNC_PENDING
                ? PlaygroundFailure.Code.ACTIVITY_SYNC_PENDING : PlaygroundFailure.Code.PLAYGROUND_UNAVAILABLE));
        }
        catch (RuntimeException unavailable) { return PlaygroundWire.failure(new PlaygroundFailure(PlaygroundFailure.Code.PLAYGROUND_UNAVAILABLE)); }
    }
}
