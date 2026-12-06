package com.pinpop.opsobservability.bootstrap;

import com.pinpop.opsobservability.application.service.HttpSliSchema;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.core.MethodParameter;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.support.HandlerMethodReturnValueHandler;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityReturnValueHandler;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Records the completed servlet exchange once, including async timeout and security rejection. */
@ApiRuntime
public class HttpSliConfiguration {
    static final String RESULT = HttpSliConfiguration.class.getName() + ".result";
    private static final Duration[] FAST = seconds(.05, .1, .25, .5, 1, 2, 5, 10);
    private static final Duration[] SLOW = seconds(.1, .5, 1, 2, 5, 10, 30, 60, 120);

    @Bean
    org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter> httpSliFilter(
            MeterRegistry registry, ObjectProvider<RequestMappingHandlerMapping> mappings,
            ObjectProvider<com.pinpop.opsobservability.application.port.in.RuntimeTelemetry> telemetry) {
        return tracedFilter(registry, mappings, telemetry.getIfAvailable(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry::none));
    }

    private org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter> tracedFilter(
            MeterRegistry registry, ObjectProvider<RequestMappingHandlerMapping> mappings,
            com.pinpop.opsobservability.application.port.in.RuntimeTelemetry telemetry) {
        var registration = new org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter>();
        registration.setFilter(new org.springframework.web.filter.OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, jakarta.servlet.FilterChain chain)
                    throws jakarta.servlet.ServletException, java.io.IOException {
                var handler = resolve(request, mappings);
                var exchange = new Exchange(request, response, registry, HttpSliHandlers.group(handler), telemetry);
                if (HttpSliHandlers.asyncOrigin(handler)) exchange.span.retain();
                var active = exchange.span.activate();
                // MVC callable execution has its own thread; pass only this request's opaque span.
                org.springframework.web.context.request.async.WebAsyncUtils.getAsyncManager(request)
                    .registerCallableInterceptor("pinpop-safe-trace", new org.springframework.web.context.request.async.CallableProcessingInterceptor() {
                        private final ThreadLocal<com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.Binding> binding = new ThreadLocal<>();
                        @Override public <T> void preProcess(NativeWebRequest ignored, java.util.concurrent.Callable<T> task) { binding.set(exchange.span.activate()); }
                        @Override public <T> void postProcess(NativeWebRequest ignored, java.util.concurrent.Callable<T> task, Object result) {
                            var value = binding.get(); binding.remove(); if (value != null) value.close();
                        }
                    });
                try { chain.doFilter(request, response); }
                catch (jakarta.servlet.ServletException | java.io.IOException | RuntimeException failure) {
                    exchange.failed = true;
                    throw failure;
                } finally {
                    active.close();
                    if (request.isAsyncStarted()) {
                        try { request.getAsyncContext().addListener(exchange); }
                        catch (IllegalStateException completed) { exchange.record(); }
                    } else exchange.record();
                }
            }
        });
        registration.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 5);
        registration.setAsyncSupported(true);
        return registration;
    }

    // Direct test callers retain the existing metrics-only construction.
    org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter> httpSliFilter(
            MeterRegistry registry, ObjectProvider<RequestMappingHandlerMapping> mappings) {
        return tracedFilter(registry, mappings, com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.none());
    }

    static final class Exchange implements jakarta.servlet.AsyncListener {
        private final HttpServletRequest request;
        private final jakarta.servlet.http.HttpServletResponse response;
        private final MeterRegistry registry;
        private final String group;
        private final long started = System.nanoTime();
        private final java.util.concurrent.atomic.AtomicBoolean recorded = new java.util.concurrent.atomic.AtomicBoolean();
        private volatile boolean failed;
        private final com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.Span span;
        Exchange(HttpServletRequest request, jakarta.servlet.http.HttpServletResponse response, MeterRegistry registry, String group, com.pinpop.opsobservability.application.port.in.RuntimeTelemetry telemetry) {
            this.request = request; this.response = response; this.registry = registry; this.group = group;
            // Deliberately never read public traceparent, tracestate or baggage.
            this.span = telemetry.begin(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.Operation.HTTP_REQUEST,
                new com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.Fields("http", "request", null, group), null, true);
        }
        @Override public void onTimeout(jakarta.servlet.AsyncEvent event) { failed = true; }
        @Override public void onError(jakarta.servlet.AsyncEvent event) { failed = true; }
        @Override public void onComplete(jakarta.servlet.AsyncEvent event) { record(); }
        @Override public void onStartAsync(jakarta.servlet.AsyncEvent event) { event.getAsyncContext().addListener(this); }
        private void record() {
            if (!recorded.compareAndSet(false, true)) return;
            try { recordDuration(registry, group, result(request, group, response.getStatus(), failed), System.nanoTime() - started); }
            catch (RuntimeException ignored) { /* Metric failure cannot change the response/commit. */ }
            span.finish(result(request, group, response.getStatus(), failed), failed ? "stage_failure" : null, request.getMethod(), response.getStatus(), 0);
        }
    }

    static void recordDuration(MeterRegistry registry, String group, String result, long elapsedNanos) {
        Timer.builder(HttpSliSchema.TIMER).tags("group", group, "result", result)
            .serviceLevelObjectives(group.equals("auth_provider") || group.equals("sync_extract") ? SLOW : FAST)
            .register(registry).record(Math.max(0, elapsedNanos), TimeUnit.NANOSECONDS);
    }

    private static HandlerMethod resolve(HttpServletRequest request, ObjectProvider<RequestMappingHandlerMapping> mappings) {
        // Security can terminate before DispatcherServlet. Use the actual registered mappings,
        // including path variables, rather than persisting/guessing from the request URI.
        for (RequestMappingHandlerMapping mapping : mappings.orderedStream().toList()) {
            try {
                var chain = mapping.getHandler(request);
                if (chain != null && chain.getHandler() instanceof HandlerMethod handler) return handler;
            } catch (Exception ignored) { /* Unsupported mapping remains bounded/unmatched. */ }
        }
        return null;
    }

    static String result(HttpServletRequest request, String group, int status, boolean error) {
        if (group.equals("unmatched")) return "excluded";
        if (error || status >= 500) return "bad";
        if (request.getAttribute(RESULT) instanceof String value && HttpSliSchema.RESULTS.contains(value)) return value;
        if (request.getAttribute(com.pinpop.auth.application.port.in.HttpOutcome.class.getName())
                instanceof com.pinpop.auth.application.port.in.HttpOutcome.Result value) return lower(value);
        if (request.getAttribute(com.pinpop.extractionjob.application.port.in.HttpOutcome.class.getName())
                instanceof com.pinpop.extractionjob.application.port.in.HttpOutcome.Result value) return lower(value);
        if (request.getAttribute(com.pinpop.savedplacecard.application.port.in.HttpOutcome.class.getName())
                instanceof com.pinpop.savedplacecard.application.port.in.HttpOutcome.Result value) return lower(value);
        if (request.getAttribute(com.pinpop.myhome.application.port.in.HttpOutcome.class.getName())
                instanceof com.pinpop.myhome.application.port.in.HttpOutcome.Result value) return lower(value);
        return status >= 200 && status < 300 ? "good" : "bad";
    }

    @Bean
    static BeanPostProcessor selectedHttpOutcome() {
        return new BeanPostProcessor() {
            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof RequestMappingHandlerAdapter adapter && adapter.getReturnValueHandlers() != null) {
                    adapter.setReturnValueHandlers(adapter.getReturnValueHandlers().stream()
                        .map(handler -> handler instanceof ResponseEntityReturnValueHandler ? selected(handler) : handler).toList());
                }
                if (bean instanceof org.springframework.web.servlet.HandlerExceptionResolver resolver) selectExceptionResponses(resolver);
                return bean;
            }
        };
    }

    private static void selectExceptionResponses(org.springframework.web.servlet.HandlerExceptionResolver resolver) {
        if (resolver instanceof org.springframework.web.servlet.handler.HandlerExceptionResolverComposite composite
                && composite.getExceptionResolvers() != null) composite.getExceptionResolvers().forEach(HttpSliConfiguration::selectExceptionResponses);
        if (resolver instanceof org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver exceptions
                && exceptions.getReturnValueHandlers() != null) {
            exceptions.setReturnValueHandlers(exceptions.getReturnValueHandlers().getHandlers().stream()
                .map(handler -> handler instanceof org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor
                    || handler instanceof ResponseEntityReturnValueHandler ? selected(handler) : handler).toList());
        }
    }

    static HandlerMethodReturnValueHandler selected(HandlerMethodReturnValueHandler delegate) {
        return new HandlerMethodReturnValueHandler() {
            @Override public boolean supportsReturnType(MethodParameter type) { return delegate.supportsReturnType(type); }
            @Override public void handleReturnValue(Object value, MethodParameter type,
                    ModelAndViewContainer container, NativeWebRequest webRequest) throws Exception {
                String result = typedResult(value);
                HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
                try {
                    delegate.handleReturnValue(value, type, container, webRequest);
                    if (request != null && result != null) request.setAttribute(RESULT, result);
                } catch (Exception failure) {
                    if (request != null) request.setAttribute(RESULT, "bad");
                    throw failure;
                }
            }
        };
    }

    private static String typedResult(Object response) {
        if (response instanceof com.pinpop.auth.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        if (response instanceof com.pinpop.extraction.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        if (response instanceof com.pinpop.extractionjob.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        if (response instanceof com.pinpop.placeresolution.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        if (response instanceof com.pinpop.savedplacecard.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        if (response instanceof com.pinpop.myhome.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        if (response instanceof com.pinpop.savedplacecourse.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        if (response instanceof com.pinpop.announcements.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        if (response instanceof com.pinpop.support.application.port.in.HttpOutcome value) return lower(value.httpOutcome());
        return null;
    }

    private static String lower(Enum<?> result) { return result.name().toLowerCase(Locale.ROOT); }
    private static Duration[] seconds(double... seconds) {
        return java.util.Arrays.stream(seconds).mapToObj(value -> Duration.ofMillis((long) (value * 1000))).toArray(Duration[]::new);
    }
}
