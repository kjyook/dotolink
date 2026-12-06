package com.pinpop.modelinference.architecture.fixtures.selfregistration.repeatablescan.infrastructure;

import org.springframework.context.annotation.ComponentScan;

@ComponentScan("com.pinpop.first")
@ComponentScan("com.pinpop.second")
public final class RepeatedComponentScanAdapter {
}
