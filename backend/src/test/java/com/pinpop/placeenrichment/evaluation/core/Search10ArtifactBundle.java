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

/** Versioned W3 policy, fixture, and model-contract bundle. */
public final class Search10ArtifactBundle {

	public static final String VERSION = "search10-select3-extract3-contract.v6";
	private static final String ROOT = "place-enrichment/search-llm-evaluation/";
	private static final List<String> FILES = List.of(
			"artifact-manifest-v1.json",
			"candidate-output-schema-v1.json",
			"candidate-system-v1.txt",
			"judge-output-schema-v1.json",
			"judge-system-v1.txt",
			"synthetic-corpus-v1.json",
			"search10-contract-manifest-v3.json",
			"search10-contract-manifest-v4.json",
			"search10-contract-manifest-v5.json",
			"search10-contract-manifest-v6.json",
			"search10-synthetic-corpus-v2.json",
			"search10-candidate-system-v2.txt",
			"search10-candidate-system-v3.txt",
			"search10-candidate-system-v4.txt",
			"search10-candidate-system-v5.txt",
			"search10-candidate-output-schema-v2.json",
			"search10-selection-system-v1.txt",
			"search10-selection-output-schema-v1.json",
			"single-candidate-judge-output-schema-v1.json",
			"single-candidate-judge-system-v1.txt");

	private final Map<String, String> text;
	private final String digest;

	private Search10ArtifactBundle(Map<String, String> text, String digest) {
		this.text = Map.copyOf(text);
		this.digest = digest;
	}

	public static Search10ArtifactBundle load() {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update((VERSION + "\n").getBytes(StandardCharsets.UTF_8));
			Map<String, String> text = new LinkedHashMap<>();
			for (String file : FILES) {
				byte[] bytes = resource(file);
				digest.update((file + "\u0000" + bytes.length + "\u0000")
						.getBytes(StandardCharsets.UTF_8));
				digest.update(bytes);
				String value = new String(bytes, StandardCharsets.UTF_8);
				text.put(file, value.endsWith("\n")
						? value.substring(0, value.length() - 1) : value);
			}
			return new Search10ArtifactBundle(text,
					HexFormat.of().formatHex(digest.digest()));
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	public String manifest() { return get("search10-contract-manifest-v6.json"); }

	public String syntheticCorpus() { return get("search10-synthetic-corpus-v2.json"); }

	public String candidateSchema() { return get("search10-candidate-output-schema-v2.json"); }

	public String candidateSystem() { return get("search10-candidate-system-v5.txt"); }

	public String selectionSystem() { return get("search10-selection-system-v1.txt"); }

	public String selectionSchema() { return get("search10-selection-output-schema-v1.json"); }

	public String singleJudgeSchema() {
		return get("single-candidate-judge-output-schema-v1.json");
	}

	public String singleJudgeSystem() {
		return get("single-candidate-judge-system-v1.txt");
	}

	public String baseArtifactManifest() { return get("artifact-manifest-v1.json"); }

	public String digest() { return this.digest; }

	private String get(String name) {
		String value = this.text.get(name);
		if (value == null) {
			throw new IllegalStateException("missing Search10 artifact: " + name);
		}
		return value;
	}

	private static byte[] resource(String file) {
		try (InputStream input = Search10ArtifactBundle.class.getClassLoader()
				.getResourceAsStream(ROOT + file)) {
			if (input == null) {
				throw new IllegalStateException("missing Search10 artifact: " + file);
			}
			return input.readAllBytes();
		}
		catch (IOException failure) {
			throw new IllegalStateException("cannot read Search10 artifact: " + file, failure);
		}
	}

	@Override
	public String toString() {
		return "Search10ArtifactBundle[version=" + VERSION + ", digest=" + this.digest + "]";
	}
}
