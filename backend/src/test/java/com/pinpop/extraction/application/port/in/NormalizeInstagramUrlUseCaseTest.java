package com.pinpop.extraction.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;

import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;

class NormalizeInstagramUrlUseCaseTest {

	private final NormalizeInstagramUrlUseCase useCase = new NormalizeInstagramUrlService();

	@TestFactory
	Stream<DynamicTest> applicationBoundaryKeepsEveryCanonicalV2UrlGrammarCase() {
		JsonNode cases = PreviewJson.canonicalMapper().readTree(
				ContractFixtures.read(ContractFixtures.FIXTURE_DIR.resolve("url-cases.json")));
		return Stream.concat(
				List.copyOf(cases.get("accept").values()).stream().map(entry ->
					DynamicTest.dynamicTest(entry.get("note").asString(), () -> {
						NormalizeInstagramUrlUseCase.Result result =
								this.useCase.normalize(entry.get("url").asString());
						assertThat(result).isInstanceOfSatisfying(
								NormalizeInstagramUrlUseCase.Accepted.class,
								accepted -> {
									assertThat(accepted.target().normalizedUrl())
											.isEqualTo(entry.get("normalizedUrl").asString());
									assertThat(accepted.target().inputRouteKind().name())
											.isEqualTo(entry.get("inputRouteKind").asString());
								});
					})),
				List.copyOf(cases.get("reject").values()).stream().map(entry ->
					DynamicTest.dynamicTest(entry.get("note").asString(), () -> {
						NormalizeInstagramUrlUseCase.Result result =
								this.useCase.normalize(entry.get("url").asString());
						assertThat(result).isInstanceOfSatisfying(
								NormalizeInstagramUrlUseCase.Rejected.class,
								rejected -> assertThat(rejected.problemCode().name())
										.isEqualTo(entry.get("problemCode").asString()));
					})));
	}
}
