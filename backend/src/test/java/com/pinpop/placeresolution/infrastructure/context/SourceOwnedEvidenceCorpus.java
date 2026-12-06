package com.pinpop.placeresolution.infrastructure.context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Repository-owned synthetic shapes; never acquired Caption or provider output. */
public final class SourceOwnedEvidenceCorpus {
	public static final List<String> IDS = List.of("nine-numbered-regions", "single-late-pin-address",
			"eight-numbered-three-branches", "eight-pin-addresses", "single-explicit-header-unicode");
	private SourceOwnedEvidenceCorpus() {}
	public static JsonNode fixture(String id) {
		try (var stream = SourceOwnedEvidenceCorpus.class.getResourceAsStream(
				"/place-resolution/source-context-v2/owned-evidence/" + id + ".json")) {
			if (stream == null) throw new IllegalArgumentException("unknown synthetic shape");
			return JsonMapper.builder().build().readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
		} catch (IOException exception) { throw new IllegalStateException("fixture unavailable", exception); }
	}
}
