package com.pinpop.placeenrichment.evaluation.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** An opt-in successor bundle: legacy load(), resource bytes and runner defaults remain unchanged. */
public final class MapFirstArtifactBundle {
	public static final String VERSION = "kakao-map-first-evidence-repair-contract.v2";
	private static final String ROOT = "place-enrichment/search-llm-evaluation/";
	private static final List<String> FILES = List.of("map-first-contract-manifest-v2.json",
			"map-first-map-system-v1.txt", "map-first-web-system-v1.txt", "map-first-keyword-merge-schema-v1.json",
			"map-first-evidence-repair-system-v2.txt");
	private final Search10ArtifactBundle legacy;
	private final Map<String, String> text;
	private final String digest;
	private MapFirstArtifactBundle(Search10ArtifactBundle legacy, Map<String, String> text, String digest) {
		this.legacy = legacy; this.text = Map.copyOf(text); this.digest = digest;
	}
	public static MapFirstArtifactBundle load() {
		Search10ArtifactBundle legacy = Search10ArtifactBundle.load();
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update((VERSION + "\n" + legacy.digest() + "\n").getBytes(StandardCharsets.UTF_8));
			Map<String, String> text = new LinkedHashMap<>();
			for (String file : FILES) {
				try (InputStream stream = MapFirstArtifactBundle.class.getClassLoader().getResourceAsStream(ROOT + file)) {
					if (stream == null) throw new IllegalStateException("missing map-first artifact: " + file);
					byte[] bytes = stream.readAllBytes();
					digest.update((file + "\u0000" + bytes.length + "\u0000").getBytes(StandardCharsets.UTF_8));
					digest.update(bytes); text.put(file, new String(bytes, StandardCharsets.UTF_8));
				}
			}
			return new MapFirstArtifactBundle(legacy, text, HexFormat.of().formatHex(digest.digest()));
		}
		catch (IOException | NoSuchAlgorithmException failure) { throw new IllegalStateException("cannot read map-first bundle", failure); }
	}
	public String manifest() { return text.get("map-first-contract-manifest-v2.json"); }
	public String digest() { return digest; }
	public String system(MapFirstEnrichmentContract.Stage stage) {
		return legacy.candidateSystem() + "\n" + text.get(stage == MapFirstEnrichmentContract.Stage.MAP
				? "map-first-map-system-v1.txt" : "map-first-web-system-v1.txt")
				+ "\n" + text.get("map-first-evidence-repair-system-v2.txt");
	}
	public String schema() {
		var json = JsonMapper.builder().build();
		ObjectNode root = (ObjectNode) json.readTree(legacy.candidateSchema());
		((ObjectNode) root.get("properties")).set("keywordMerges", json.readTree(text.get("map-first-keyword-merge-schema-v1.json")));
		return json.writeValueAsString(root);
	}
	@Override public String toString() { return "MapFirstArtifactBundle[version=" + VERSION + ", digest=" + digest + "]"; }
}
