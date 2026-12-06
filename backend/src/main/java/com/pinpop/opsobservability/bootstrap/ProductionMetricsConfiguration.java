package com.pinpop.opsobservability.bootstrap;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.opsobservability.application.service.ProviderMetricSchema;
import com.pinpop.opsobservability.application.service.ProviderTelemetryService;
import com.pinpop.opsobservability.infrastructure.metrics.MicrometerProviderMetricSink;
import com.pinpop.opsobservability.infrastructure.price.ProviderPriceBook;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.common.KeyValues;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.config.MeterFilterReply;
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig;
import com.pinpop.opsobservability.application.service.NeutralMetricSchema;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationConvention;

/** Platform-only plumbing: no feature state, payloads or credential authority. */
public abstract class ProductionMetricsConfiguration {
	private static final Set<String> BUSINESS_TAGS = Set.of("role", "stage", "provider", "outcome",
			"reason", "channel", "route", "state", "operation", "diagnostic", "normalizationPolicy", "platform");
	private static final Set<String> JVM_TAGS = Set.of("pool", "area", "id", "action", "cause", "state");
	private static final Set<String> HTTP_TAGS = Set.of("method", "status", "outcome", "exception", "uri");

	private static final Set<String> HEALTH = Set.of("/actuator/health",
			"/actuator/health/liveness", "/actuator/health/readiness");

	@Bean
	ProviderPriceBook providerPriceBook(org.springframework.core.env.Environment environment) {
		return ProviderPriceBook.load(environment.getProperty("PINPOP_PROVIDER_PRICE_FILE"));
	}

	@Bean
	com.pinpop.opsobservability.application.port.in.CalculateProviderUsageCostUseCase calculateProviderUsageCost(ProviderPriceBook prices){
		return new com.pinpop.opsobservability.application.service.CalculateProviderUsageCostService(prices);
	}

	@Bean
	ProviderTelemetry providerTelemetry(MeterRegistry registry, ProviderPriceBook prices, com.pinpop.opsobservability.application.port.in.RuntimeTelemetry traces) {
		try { Gauge.builder(ProviderMetricSchema.PRICE, prices, book -> book.valid() ? 1 : 0).register(registry); }
		catch (RuntimeException ignored) { /* Export failure must not block application startup. */ }
		return new TracingProviderTelemetry(new ProviderTelemetryService(new MicrometerProviderMetricSink(registry), prices, java.time.Clock.systemUTC()), traces);
	}

	@Bean
	MeterFilter providerPriceVersionLabels(ProviderPriceBook prices) {
		return new MeterFilter() {
			@Override public MeterFilterReply accept(Meter.Id id) {
				return id.getName().equals(ProviderMetricSchema.ESTIMATED)
						&& (id.getTag("price_version") == null || !prices.versions().contains(id.getTag("price_version")))
						? MeterFilterReply.DENY : MeterFilterReply.NEUTRAL;
			}
		};
	}

	@Bean
	MeterFilter privateMetricLabels() {
		return new MeterFilter() {
		@Override public Meter.Id map(Meter.Id id) {
			if (id.getName().startsWith("http.server.requests")) {
				// Micrometer adds error in addition to Spring's existing exception label.
				return id.replaceTags(id.getTags().stream().filter(tag -> !tag.getKey().equals("error")).toList());
			}
			if (id.getName().startsWith("jdbc.connections.")) {
				return id.replaceTags(id.getTags().stream().map(tag -> tag.getKey().equals("name")
						? Tag.of("pool", tag.getValue()) : tag).toList());
			}
			if (id.getName().startsWith("jvm.gc.")) {
				return id.replaceTags(id.getTags().stream().map(tag -> tag.getKey().equals("gc")
						? Tag.of("id", tag.getValue()) : tag).toList());
			}
			return id;
		}
		@Override public DistributionStatisticConfig configure(Meter.Id id,DistributionStatisticConfig config) {
            if(!NeutralMetricSchema.enrichmentHistogram(id.getName()))return config;
            double[] seconds={0.01,0.05,0.1,0.25,0.5,1,2,5,10,20,30,60,120,300,600,1200,1800,3600,21600,86400};
            return DistributionStatisticConfig.builder().serviceLevelObjectives(
                java.util.Arrays.stream(seconds).map(value->value*1_000_000_000).toArray()).build().merge(config);
        }
		@Override public MeterFilterReply accept(Meter.Id id) {
			String name = id.getName();
            if (name.equals(com.pinpop.opsobservability.application.service.HttpSliSchema.TIMER)) {
                var tags = new java.util.HashMap<String, String>();
                id.getTags().forEach(tag -> tags.put(tag.getKey(), tag.getValue()));
                return com.pinpop.opsobservability.application.service.HttpSliSchema.accepts(tags)
                    ? MeterFilterReply.NEUTRAL : MeterFilterReply.DENY;
            }
            if (name.equals("pinpop.extraction.jobs.stage") || name.equals("pinpop.extraction.jobs.worker.failure")) {
                var tags = new java.util.HashMap<String, String>();
                id.getTags().forEach(tag -> tags.put(tag.getKey(), tag.getValue()));
                return com.pinpop.opsobservability.application.service.AsyncMetricSchema.accepts(name, tags)
                    ? MeterFilterReply.NEUTRAL : MeterFilterReply.DENY;
            }
            if (com.pinpop.opsobservability.application.service.NeutralMetricSchema.owns(name)) {
                var tags = new java.util.HashMap<String, String>();
                id.getTags().forEach(tag -> tags.put(tag.getKey(), tag.getValue()));
                return com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts(name, tags)
                    ? MeterFilterReply.NEUTRAL : MeterFilterReply.DENY;
            }
			if (Set.of(ProviderMetricSchema.DISPATCH, ProviderMetricSchema.RESULT, ProviderMetricSchema.USAGE,
					ProviderMetricSchema.ESTIMATED, ProviderMetricSchema.REPORTED, ProviderMetricSchema.COST,
					ProviderMetricSchema.PRICE).contains(name)) {
				var tags = new java.util.HashMap<String, String>();
				id.getTags().forEach(tag -> tags.put(tag.getKey(), tag.getValue()));
				// Exact configured versions are checked by the separate bootstrap filter.
				var versions = id.getTags().stream().filter(tag -> tag.getKey().equals("price_version"))
						.map(Tag::getValue).filter(value -> value.matches("[a-z0-9-]{1,32}"))
						.collect(java.util.stream.Collectors.toSet());
				return ProviderMetricSchema.accepts(name, tags, versions) ? MeterFilterReply.NEUTRAL : MeterFilterReply.DENY;
			}
			Set<String> allowed = name.startsWith("pinpop.") ? BUSINESS_TAGS
					: name.startsWith("jvm.") ? JVM_TAGS
					: name.startsWith("http.server.requests") ? HTTP_TAGS
					: name.startsWith("hikaricp.") ? Set.of("pool")
					: name.startsWith("jdbc.connections.") ? Set.of("pool")
					: name.startsWith("process.") || name.startsWith("system.cpu.") ? Set.of() : null;
			// Host disk/broker are scraped independently. Do not export framework path,
			// connection name, client URL or arbitrary future label fallbacks.
			return allowed == null || id.getTags().stream().anyMatch(tag -> !allowed.contains(tag.getKey()))
					? MeterFilterReply.DENY : MeterFilterReply.NEUTRAL;
		}
		};
	}

	@Bean
	FilterRegistrationBean<Filter> privateManagementSurface() {
		FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
		registration.setFilter((request, response, chain) -> {
			HttpServletRequest http = (HttpServletRequest) request;
			String path = http.getRequestURI();
			if (path.equals("/actuator") || path.startsWith("/actuator/")) {
				boolean read = "GET".equals(http.getMethod());
				boolean allowed = HEALTH.contains(path) && (read || "HEAD".equals(http.getMethod()))
						|| path.equals("/actuator/prometheus") && read;
				if (!allowed) {
					// Preserve the existing disabled discovery root's 404 contract.
					((HttpServletResponse) response).setStatus(path.equals("/actuator") ? 404 : 403);
					return;
				}
			}
			chain.doFilter(request, response);
		});
		// Prometheus is intentionally unauthenticated on the private task port. The production
		// ALB/edge denies it; only the monitoring SG may scrape. No X-Forwarded-* trust here.
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
		return registration;
	}

	@Bean
	ServerRequestObservationConvention privateHttpObservationConvention() {
		return new DefaultServerRequestObservationConvention() {
			@Override
			public KeyValues getHighCardinalityKeyValues(ServerRequestObservationContext context) {
				return KeyValues.empty();
			}
			// Spring's low-cardinality URI is the MVC route pattern, never request URI;
			// unmatched/security-rejected requests remain UNKNOWN/NOT_FOUND.
		};
	}

	@ApiRuntime
	public static class Api extends ProductionMetricsConfiguration { }

	@WorkerRuntime
	public static class Worker extends ProductionMetricsConfiguration {
        @Bean(destroyMethod="close")
        com.pinpop.opsobservability.infrastructure.metrics.WorkerContainerMemory workerContainerMemory(MeterRegistry registry) {
            return new com.pinpop.opsobservability.infrastructure.metrics.WorkerContainerMemory(registry);
        }
    }
}
