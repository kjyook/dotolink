package com.pinpop.placeresolution.api.bookmarkimport;

import com.pinpop.placeresolution.api.MapPlaceSearchOwnerResolver;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;

@RestController
public final class NaverBookmarkImportController {
    private final NaverBookmarkImportUseCase imports;
    private final MapPlaceSearchOwnerResolver owners;
    public NaverBookmarkImportController(NaverBookmarkImportUseCase imports, MapPlaceSearchOwnerResolver owners) {
        this.imports = imports; this.owners = owners;
    }
    @PostMapping("/api/v3/naver-bookmark-imports/preview")
    public WebAsyncTask<ResponseEntity<byte[]>> preview(HttpServletRequest request, Authentication authentication) {
        return execute(request, authentication, true);
    }
    @PostMapping("/api/v3/naver-bookmark-imports/resolve")
    public WebAsyncTask<ResponseEntity<byte[]>> resolve(HttpServletRequest request, Authentication authentication) {
        return execute(request, authentication, false);
    }
    private WebAsyncTask<ResponseEntity<byte[]>> execute(HttpServletRequest request, Authentication authentication, boolean preview) {
        var owner = owners.owner(authentication); long millis = preview ? 120_000 : 8_000;
        long deadline = System.nanoTime() + millis * 1_000_000L; var cancelled = new AtomicBoolean();
        var task = new WebAsyncTask<ResponseEntity<byte[]>>(millis, () -> {
            if (owner == null) return BookmarkImportHttp.problem(503, "IMPORT_DISABLED", 0);
            try {
                var body = BookmarkImportHttp.read(request, preview ? 16_384 : 65_536, deadline);
                if (preview) {
                    String url = BookmarkImportHttp.previewUrl(body);
                    return BookmarkImportHttp.ok(imports.preview(owner, url, deadline, cancelled::get), 16_777_216);
                }
                var result = imports.resolve(owner, BookmarkImportHttp.single(body, "itemToken", 32768), deadline, cancelled::get);
                var wire = new LinkedHashMap<String,Object>(); wire.put("state", result.state()); wire.put("reason", result.reason());
                if (result.state() == NaverBookmarkImportUseCase.ResolutionState.READY) {
                    wire.put("saveRequest", result.saveRequest()); wire.put("saveAuthorizationToken", result.saveAuthorizationToken());
                    wire.put("dataEpoch", result.dataEpoch()); wire.put("expiresAt", result.expiresAt());
                }
                return BookmarkImportHttp.ok(wire, 196_608);
            } catch (Exception failure) { return BookmarkImportHttp.failure(failure); }
        });
        task.onTimeout(() -> { cancelled.set(true); return BookmarkImportHttp.problem(503, "PROVIDER_UNAVAILABLE", 0); });
        task.onError(() -> { cancelled.set(true); return BookmarkImportHttp.problem(503, "PROVIDER_UNAVAILABLE", 0); });
        task.onCompletion(() -> cancelled.set(true)); return task;
    }
}
