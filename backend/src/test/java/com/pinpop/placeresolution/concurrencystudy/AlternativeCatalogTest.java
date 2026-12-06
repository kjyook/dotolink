package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AlternativeCatalogTest {

	private final ObjectMapper mapper = new ObjectMapper();

	@Test
	void exactTenEntriesStayOrderedAndOutsideCandidateSurfaces() {
		var json = AlternativeCatalog.toJson(this.mapper);

		AlternativeCatalog.validate(json);
		assertThat(json).hasSize(10);
		assertThat(json.get(4).path("id").asText())
				.isEqualTo("alt-route-aware-weighted-or-reserved-admission");
		assertThat(json.get(4).path("reconsiderationTriggers")).hasSize(3);
	}

	@Test
	void missingTriggerAndReorderingFailClosed() {
		var missing = AlternativeCatalog.toJson(this.mapper);
		((tools.jackson.databind.node.ArrayNode) missing.get(4)
				.path("reconsiderationTriggers")).remove(1);
		assertThatThrownBy(() -> AlternativeCatalog.validate(missing))
				.isInstanceOf(IllegalStateException.class);

		var reordered = AlternativeCatalog.toJson(this.mapper);
		var held = reordered.get(0).deepCopy();
		reordered.set(0, reordered.get(1));
		reordered.set(1, held);
		assertThatThrownBy(() -> AlternativeCatalog.validate(reordered))
				.isInstanceOf(IllegalStateException.class);
	}
}
