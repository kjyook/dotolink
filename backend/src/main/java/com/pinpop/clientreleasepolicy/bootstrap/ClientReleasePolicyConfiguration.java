package com.pinpop.clientreleasepolicy.bootstrap;

import com.pinpop.clientreleasepolicy.api.ClientReleasePolicyController;
import com.pinpop.clientreleasepolicy.application.port.in.ClientReleasePolicy;
import com.pinpop.clientreleasepolicy.application.port.in.ReadClientReleasePolicy;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

@ApiRuntime
@Import(ClientReleasePolicyController.class)
public class ClientReleasePolicyConfiguration {
    static final String PREFIX = "PINPOP_IOS_UPDATE_POLICY_";

    @Bean
    ReadClientReleasePolicy readClientReleasePolicy(Environment environment) {
        ClientReleasePolicy snapshot = parse(environment);
        return () -> snapshot;
    }

    static ClientReleasePolicy parse(Environment env) {
        String enabled = env.getProperty(PREFIX + "ENABLED");
        String revision = env.getProperty(PREFIX + "REVISION");
        String minimum = env.getProperty(PREFIX + "MINIMUM_VERSION");
        String recommended = env.getProperty(PREFIX + "RECOMMENDED_VERSION");
        if (enabled == null && revision == null && minimum == null && recommended == null) {
            return new ClientReleasePolicy(false, 0, "1.0.3", "1.0.4");
        }
        if (!("true".equals(enabled) || "false".equals(enabled)) || revision == null
                || !revision.matches("0|[1-9][0-9]{0,9}")) {
            throw new IllegalArgumentException("Invalid or partial iOS release policy tuple");
        }
        try {
            return new ClientReleasePolicy(Boolean.parseBoolean(enabled), Integer.parseInt(revision),
                    minimum, recommended);
        } catch (IllegalArgumentException ignored) {
            throw new IllegalArgumentException("Invalid or partial iOS release policy tuple");
        }
    }
}
