package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.regex.Pattern;

import com.pinpop.PinpopBackendApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

class RuntimeComponentScanContractTest {

	@Test
	void rootApplicationUsesOneExplicitBootScanWithDefaultFiltersAndInboundExclusion() {
		assertThat(PinpopBackendApplication.class.isAnnotationPresent(SpringBootApplication.class))
				.isFalse();
		assertThat(PinpopBackendApplication.class.isAnnotationPresent(SpringBootConfiguration.class))
				.isTrue();

		EnableAutoConfiguration autoConfiguration =
				PinpopBackendApplication.class.getAnnotation(EnableAutoConfiguration.class);
		assertThat(autoConfiguration.exclude()).containsExactly(DataSourceAutoConfiguration.class);

		ComponentScan componentScan =
				PinpopBackendApplication.class.getAnnotation(ComponentScan.class);
		assertThat(componentScan).isNotNull();
		assertThat(componentScan.basePackages()).isEmpty();
		assertThat(componentScan.basePackageClasses()).isEmpty();

		ComponentScan.Filter[] filters = componentScan.excludeFilters();
		assertThat(filters).hasSize(3);
		assertThat(Arrays.stream(filters))
				.anySatisfy(filter -> assertCustomFilter(filter, TypeExcludeFilter.class))
				.anySatisfy(filter -> assertCustomFilter(
						filter, AutoConfigurationExcludeFilter.class));

		ComponentScan.Filter inbound = Arrays.stream(filters)
				.filter(filter -> filter.type() == FilterType.REGEX)
				.findFirst()
				.orElseThrow();
		assertThat(inbound.pattern()).hasSize(1);
		Pattern pattern = Pattern.compile(inbound.pattern()[0]);
		assertThat(pattern.matcher("com.pinpop.extraction.api.ExtractionPreviewController").matches())
				.isTrue();
		assertThat(pattern.matcher("com.pinpop.auth.worker.account.AccountListener").matches())
				.isTrue();
		assertThat(pattern.matcher("com.pinpop.extraction.bootstrap.ExtractionBootstrapConfiguration").matches())
				.isFalse();
		assertThat(pattern.matcher("com.pinpop.worker.bootstrap.WorkerRabbitConnectionProbeConfiguration").matches())
				.isFalse();
	}

	private static void assertCustomFilter(
			ComponentScan.Filter filter, Class<?> expectedFilter) {
		assertThat(filter.type()).isEqualTo(FilterType.CUSTOM);
		assertThat(filter.classes()).containsExactly(expectedFilter);
	}
}
