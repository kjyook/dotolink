package com.pinpop.health.bootstrap;

import com.pinpop.health.api.HealthCheckController;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.context.annotation.Import;

/** Composes the public health endpoint only for the legacy/API runtime. */
@ApiRuntime
@Import(HealthCheckController.class)
public class HealthBootstrapConfiguration {
}
