package com.pinpop.modelinference.architecture.fixtures.selfregistration.metarepeatablescan.infrastructure;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.ComponentScan;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ComponentScan("com.pinpop.first")
@ComponentScan("com.pinpop.second")
public @interface ComposedScans {
}
