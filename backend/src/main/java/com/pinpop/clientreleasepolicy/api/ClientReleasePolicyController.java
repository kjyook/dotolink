package com.pinpop.clientreleasepolicy.api;

import com.pinpop.clientreleasepolicy.application.port.in.ReadClientReleasePolicy;
import com.pinpop.clientreleasepolicy.application.port.in.ClientReleasePolicy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ClientReleasePolicyController {
    private final ReadClientReleasePolicy policy;

    public ClientReleasePolicyController(ReadClientReleasePolicy policy) { this.policy = policy; }

    @GetMapping(value = "/api/v1/client-release-policy/ios", produces = "application/json")
    public ResponseEntity<?> get(HttpServletRequest request) throws IOException {
        if (request.getQueryString() != null || request.getInputStream().read() != -1) {
            return ResponseEntity.badRequest().header("Cache-Control", "no-store").build();
        }
        if ("HEAD".equals(request.getMethod())) {
            return ResponseEntity.ok().header("Cache-Control", "no-store").header("Content-Type", "application/json").build();
        }
        ClientReleasePolicy value = policy.read();
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(new PolicyResponse(
                1, "IOS", value.enabled(), value.revision(), value.minimumSupportedVersion(),
                value.recommendedVersion(), ClientReleasePolicy.STORE_URL));
    }

    public record PolicyResponse(int schemaVersion, String platform, boolean enabled, int revision,
            String minimumSupportedVersion, String recommendedVersion, String storeUrl) { }
}
