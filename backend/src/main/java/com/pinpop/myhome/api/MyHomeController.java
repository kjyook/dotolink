package com.pinpop.myhome.api;

import com.pinpop.myhome.application.port.in.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/me/home")
public final class MyHomeController {
    private final ObjectProvider<MyHomeStorageUseCase> storage;
    private final ObjectProvider<MyHomeEconomyUseCase> economy;
    public MyHomeController(ObjectProvider<MyHomeStorageUseCase> storage, ObjectProvider<MyHomeEconomyUseCase> economy) { this.storage = storage; this.economy = economy; }
    @GetMapping public ResponseEntity<byte[]> home(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            UUID owner = owner(authentication);
            MyHomeRequestDecoder.read(request);
            var contract = MyHomeRequestDecoder.contract(request);
            // The quest policy header is independent of the catalog contract header.
            var headers = java.util.Collections.list(request.getHeaders("X-PinPop-Quest-Policy"));
            if (headers.isEmpty()) return MyHomeWire.state(useCase().getHome(owner, contract));
            if (headers.size() != 1) throw new MyHomeRequestDecoder.Invalid(400);
            return switch (headers.getFirst()) {
                case "daily-weekly-v2" -> MyHomeWire.state(useCase().getDailyWeeklyHome(owner, contract));
                case "daily-weekly-current-v3" -> MyHomeWire.state(useCase().getCurrentPeriodHome(owner, contract));
                default -> throw new MyHomeRequestDecoder.Invalid(400);
            };
        });
    }
    @GetMapping("/catalog") public ResponseEntity<byte[]> catalog(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            MyHomeRequestDecoder.read(request);
            var contract = MyHomeRequestDecoder.contract(request);
            return MyHomeWire.json(200, useCase().getCatalog(owner(authentication), contract));
        });
    }
    @PutMapping("/customization") public ResponseEntity<byte[]> customize(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> {
            var command = MyHomeRequestDecoder.customize(request, owner(authentication));
            return MyHomeWire.stored(useCase().customize(command).representation());
        });
    }
    private MyHomeStorageUseCase useCase() {
        var result = storage.getIfAvailable();
        if (result == null) throw new MyHomeFailure(MyHomeFailure.Code.HOME_UNAVAILABLE, null, null);
        return result;
    }
    @PostMapping("/attendance") public ResponseEntity<byte[]> attendance(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> MyHomeWire.stored(economy().attend(MyHomeRequestDecoder.attendance(request, owner(authentication))).representation()));
    }
    @PostMapping("/purchases") public ResponseEntity<byte[]> purchase(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> MyHomeWire.stored(economy().purchase(MyHomeRequestDecoder.purchase(request, owner(authentication))).representation()));
    }
    @PostMapping("/quest-claims") public ResponseEntity<byte[]> claim(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        return execute(request, response, () -> MyHomeWire.stored(economy().claim(MyHomeRequestDecoder.claim(request, owner(authentication))).representation()));
    }
    private MyHomeEconomyUseCase economy() {
        var result = economy.getIfAvailable();
        if (result == null) throw new MyHomeFailure(MyHomeFailure.Code.HOME_UNAVAILABLE, null, null);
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
        catch (MyHomeRequestDecoder.Invalid invalid) { return MyHomeWire.invalid(invalid.status); }
        catch (MyHomeFailure failure) { return MyHomeWire.failure(failure); }
        catch (RuntimeException unavailable) { return MyHomeWire.unavailable(); }
    }
}
