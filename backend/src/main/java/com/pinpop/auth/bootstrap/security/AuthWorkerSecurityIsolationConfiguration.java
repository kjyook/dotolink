package com.pinpop.auth.bootstrap.security;

import com.pinpop.runtime.bootstrap.WorkerRuntime;

import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;

/** Keeps the Worker HTTP graph unchanged when the API adds Spring Security. */
@WorkerRuntime
@EnableAutoConfiguration(exclude = {
		SecurityAutoConfiguration.class,
		UserDetailsServiceAutoConfiguration.class,
		ServletWebSecurityAutoConfiguration.class,
		ManagementWebSecurityAutoConfiguration.class,
		SecurityFilterAutoConfiguration.class
})
public class AuthWorkerSecurityIsolationConfiguration {
}
