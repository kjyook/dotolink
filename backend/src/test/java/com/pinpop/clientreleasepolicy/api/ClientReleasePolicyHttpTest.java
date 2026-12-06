package com.pinpop.clientreleasepolicy.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.pinpop.PinpopBackendApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes=PinpopBackendApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("api")
class ClientReleasePolicyHttpTest {
    @Autowired MockMvc mvc;
    @Test void publicPolicyNeedsNoVersionOrSession() throws Exception {
        mvc.perform(get("/api/v1/client-release-policy/ios"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(content().contentTypeCompatibleWith("application/json"))
            .andExpect(jsonPath("$.schemaVersion").value(1)).andExpect(jsonPath("$.platform").value("IOS"))
            .andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.revision").value(0))
            .andExpect(jsonPath("$.minimumSupportedVersion").value("1.0.3"))
            .andExpect(jsonPath("$.recommendedVersion").value("1.0.4"))
            .andExpect(jsonPath("$.storeUrl").value("https://apps.apple.com/app/id6819843090"));
        mvc.perform(head("/api/v1/client-release-policy/ios")).andExpect(status().isOk()).andExpect(content().string(""));
    }
    @Test void rejectsUnexpectedInputAndDoesNotExposeProtectedPaths() throws Exception {
        mvc.perform(get("/api/v1/client-release-policy/ios?version=1.0.3")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/client-release-policy/ios").content("{}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/client-release-policy/ios")).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/api/v1/auth/me")).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/v1/client-release-policy/other")).andExpect(status().isUnauthorized());
    }
}
