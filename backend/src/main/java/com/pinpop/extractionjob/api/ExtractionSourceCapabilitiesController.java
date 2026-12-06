package com.pinpop.extractionjob.api;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extractionjob.application.port.in.ReadTikTokAdmissionUseCase;
import com.pinpop.extractionjob.application.port.in.ReadYoutubeAdmissionUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class ExtractionSourceCapabilitiesController {
    private final ObjectProvider<ReadTikTokAdmissionUseCase> admission;
    private final ObjectProvider<ReadYoutubeAdmissionUseCase> youtube;

    public ExtractionSourceCapabilitiesController(ObjectProvider<ReadTikTokAdmissionUseCase> admission) {
        this(admission, null);
    }

    @Autowired
    public ExtractionSourceCapabilitiesController(ObjectProvider<ReadTikTokAdmissionUseCase> admission,
            ObjectProvider<ReadYoutubeAdmissionUseCase> youtube) {
        this.admission = admission;
        this.youtube = youtube;
    }

    @GetMapping(path = "/api/v3/extraction-source-capabilities", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> read(HttpServletRequest request) {
        var contract = SourceContractHeader.read(request);
        if (contract == SocialSourceContract.MALFORMED) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).build();
        }
        if (!contract.includesYoutube()) return read();
        var state = youtube == null ? null : youtube.getIfAvailable();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(SocialSourceContract.HEADER, contract.wire())
                .body(new SocialCapabilities("extraction-source-capabilities.v2", tiktokAdmission(),
                        admissionValue(state != null && state.enabled())));
    }

    public ResponseEntity<Capabilities> read() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Capabilities("extraction-source-capabilities.v1", tiktokAdmission()));
    }

    private String tiktokAdmission() {
        var state = admission.getIfAvailable();
        return admissionValue(state != null && state.enabled());
    }

    private static String admissionValue(boolean enabled) {
        return enabled ? "ENABLED" : "DISABLED";
    }

    public record Capabilities(String schemaVersion, String tiktokAdmission) {}
    public record SocialCapabilities(String schemaVersion, String tiktokAdmission, String youtubeAdmission) {}
}
