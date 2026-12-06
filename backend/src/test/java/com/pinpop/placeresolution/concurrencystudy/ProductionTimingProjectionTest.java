package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ProductionTimingProjectionTest {

	@Test
	void seedZeroProjectionIsCanonicalClosedAndOmitsInternalStateIdentity() {
		byte[] bytes = ProductionTimingProjection.bytes();
		var root = new ObjectMapper().readTree(bytes);

		assertThat(root.propertyNames())
				.containsExactly("schemaVersion", "logicalSecondToWallMillis", "workloads");
		assertThat(root.path("schemaVersion").asText())
				.isEqualTo(ProductionTimingProjection.VERSION);
		assertThat(root.path("logicalSecondToWallMillis").asInt()).isEqualTo(1);
		assertThat(root.path("workloads")).hasSize(6);
		assertThat(ProductionTimingProjection.digest()).hasSize(64);
		assertThat(new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
				.doesNotContain("blockId", "memberId", "targetState");
		assertThat(ProductionTimingProjection.requests("cancel-deadline"))
				.anySatisfy(request -> {
					assertThat(request.triggerKind()).isEqualTo("EXPLICIT_CANCEL");
					assertThat(request.expectedTerminalClass()).isEqualTo("CANCELLED");
				})
				.anySatisfy(request -> {
					assertThat(request.triggerKind()).isEqualTo("DEADLINE");
					assertThat(request.expectedTerminalClass()).isEqualTo("DEADLINE");
				});
		long sustainedLastOffer = ProductionTimingProjection.requests("sustained-saturation")
				.stream().mapToLong(ProductionTimingProjection.Request::offerAtNanos)
				.max().orElseThrow();
		assertThat(ProductionTimingProjection.wallNanosFromLogicalNanos(sustainedLastOffer))
				.isEqualTo(63_500_000L);
		assertThat(ProductionTimingProjection.wallNanosFromLogicalMillis(1_000L))
				.isEqualTo(1_000_000L);
	}
}
