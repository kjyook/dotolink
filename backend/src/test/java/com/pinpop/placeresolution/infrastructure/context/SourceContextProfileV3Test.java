package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class SourceContextProfileV3Test {

	@Test
	void retainsProviderCompatibilityWhileBackendRejectsOversizedPlaceAndMentionArrays() {
		var profile = new SourceContextProfileV3();
		var json = JsonMapper.builder().build();
		// The v2 provider workaround also applies to the nested v3 schema. Adding
		// places.maxItems makes Gemini reject the request before generating any JSON.
		assertThat(profile.responseSchemaJson()).doesNotContain("maxItems");
		Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
				builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources(false)))
				.getSchema(json.readTree(profile.responseSchemaJson()));
		var place = SourceContextV2Responses.place("테스트카페", "테스트카페");
		place.put("entryEvidenceQuote", null);
		var mention = Map.of("kind", "INCIDENTAL_FUTURE_PLACE",
				"placeName", SourceContextV2Responses.field("별도카페", "별도카페"),
				"relatedPlaceName", SourceContextV2Responses.field(null, null),
				"roleEvidenceQuote", "별도카페도 오픈 예정", "scopeEvidenceQuote", "별도카페도 오픈 예정");
		for (boolean oversizedPlaces : List.of(true, false)) {
			var root = SourceContextV2Responses.root(
					oversizedPlaces ? java.util.Collections.nCopies(11, place) : List.of(place));
			root.put("nonCandidateMentions",
					oversizedPlaces ? List.of() : java.util.Collections.nCopies(11, mention));
			String response = SourceContextV2Responses.json(root);
			assertThat(schema.validate(json.readTree(response))).isEmpty();
			var mapped = new SourceContextMapperV3().validate(response,
					"테스트카페\n별도카페도 오픈 예정", profile.extraction());
			assertThat(mapped.snapshot()).isNull();
			assertThat(mapped.outcome().status().name()).isEqualTo("INVALID_OUTPUT");
		}
	}

	@Test
	void acceptsExactlyTenGroundedPlacesWithoutProviderArrayCaps() {
		var places = new java.util.ArrayList<Map<String, Object>>();
		StringBuilder caption = new StringBuilder();
		for (int i = 0; i < 10; i++) {
			String name = "테스트카페" + (char) ('A' + i);
			String address = "대구 중구 동성로 " + (i + 1);
			caption.append("☕ ").append(name).append(" @test").append(i)
					.append("\n📍").append(address).append("\n\n");
			var place = SourceContextV2Responses.place(name, name);
			place.put("addressHint", SourceContextV2Responses.field(address, address));
			place.put("entryEvidenceQuote", null);
			places.add(place);
		}
		var root = SourceContextV2Responses.root(places);
		root.put("nonCandidateMentions", List.of());
		var mapped = new SourceContextMapperV3().validate(SourceContextV2Responses.json(root),
				caption.toString(), new SourceContextProfileV3().extraction());
		assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
		assertThat(mapped.snapshot().placeContexts()).hasSize(10);
	}

    @Test void providerSchemaRequiresValueAndQuoteForEveryCoreField() {
        var profile = new SourceContextProfileV3();
        var json = JsonMapper.builder().build();
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources(false)))
                .getSchema(json.readTree(profile.responseSchemaJson()));
        var place = SourceContextV2Responses.place("테스트카페", "테스트카페");
        place.put("entryEvidenceQuote", null);
        var root = SourceContextV2Responses.root(List.of(place));
        root.put("nonCandidateMentions", List.of());
        assertThat(schema.validate(json.readTree(SourceContextV2Responses.json(root)))).isEmpty();
        for (String key : List.of("placeName", "branchHint", "regionHint", "addressHint", "contextHint")) {
            var previous = place.put(key, Map.of("value", "원문 값"));
            assertThat(schema.validate(json.readTree(SourceContextV2Responses.json(root))))
                    .as("missing quote for %s", key).isNotEmpty();
            place.put(key, previous);
        }
    }

    @Test void v9SeparatesFreshContractFromPriorProducers() {
        String caption = "테스트카페";
        var place = SourceContextV2Responses.place(caption, caption);
        place.put("entryEvidenceQuote", null);
        var root = SourceContextV2Responses.root(List.of(place));
        root.put("nonCandidateMentions", List.of());
        String response = SourceContextV2Responses.json(root);
        var current = new SourceContextProfileV3().extraction();
        var previousQuoted = new SourceContextSnapshot.Extraction(current.modelId(), current.profileVersion(),
                "caption-source-entry-and-place-context-v5-city-branch-recovery", current.promptSha256(),
                current.schemaSha256(), current.mapperContractVersion());
        var previousLiteral = new SourceContextSnapshot.Extraction(current.modelId(), current.profileVersion(),
                "caption-source-entry-and-place-context-v6-literal-values",
                "206a019d7e462c535af25c5eac765dacca8e3a5a28b054c2b45f0556f7543a55",
                "e9c4c79cb08ddd716114e5aaf5b86e76779118b9512d061f9fc55a136549205b",
                current.mapperContractVersion());
        var previousRollback = new SourceContextSnapshot.Extraction(current.modelId(), current.profileVersion(),
                "caption-source-entry-and-place-context-v7-verified-quotes", current.promptSha256(),
                current.schemaSha256(), current.mapperContractVersion());
        var previousBoundaries = new SourceContextSnapshot.Extraction(current.modelId(), current.profileVersion(),
                "caption-source-entry-and-place-context-v8-quote-boundaries", current.promptSha256(),
                current.schemaSha256(), current.mapperContractVersion());
        var mapper = new SourceContextMapperV3();
        var fresh = mapper.validate(response, caption, current);
        for (var previous : List.of(previousQuoted, previousLiteral, previousRollback, previousBoundaries)) {
            var prior = mapper.validate(response, caption, previous);
            assertThat(fresh.digests().sourceContentSha256()).isEqualTo(prior.digests().sourceContentSha256());
            assertThat(fresh.digests().extractionContractSha256())
                    .isNotEqualTo(prior.digests().extractionContractSha256());
        }
    }

    @Test void actualPromptOwnsCityHashtagsNullRulesAndSeparatesItsNewCachePolicy() throws Exception {
        var p=new SourceContextProfileV3();
        assertThat(p.systemInstruction()).contains("#대구카페", "#대구신상카페", "explicitly stated CITY",
                "Without an address", "never another entry's city", "region null/null", "COMPLETE addressHint", "{\"value\":null,\"evidenceQuote\":null}");
        assertThat(p.extraction().policyVersion()).isEqualTo("caption-source-entry-and-place-context-v9-complete-roles-and-streets");
        assertThat(p.extraction().promptSha256()).isEqualTo(java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(p.systemInstruction().getBytes(java.nio.charset.StandardCharsets.UTF_8))))
                .isNotEqualTo("33804daf6544805b9bfd3a1153bd4ee5502cd52596ae26082c51c8a066e93b06");
        assertThat(p.profileVersion()).isEqualTo("gemini-place-collection-context-v3");
        assertThat(p.extraction().mapperContractVersion()).isEqualTo("place-context-mapper-v4-source-entries");
    }

}
