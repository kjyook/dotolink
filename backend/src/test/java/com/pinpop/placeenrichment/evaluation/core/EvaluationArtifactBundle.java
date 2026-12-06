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

/** Loads every versioned W1 artifact and exposes one execution-record binding digest. */
public final class EvaluationArtifactBundle {

	public static final String VERSION = "place-enrichment-search-llm-judge.v5";
	private static final String ROOT = "place-enrichment/search-llm-evaluation/";
	private static final List<String> FILES = List.of(
			"artifact-manifest-v1.json",
			"candidate-output-schema-v1.json",
			"candidate-system-v1.txt",
			"judge-output-schema-v1.json",
			"judge-system-v1.txt",
			"synthetic-corpus-v1.json");

	private final Map<String, String> text;
	private final String digest;

	private EvaluationArtifactBundle(Map<String, String> text, String digest) {
		this.text = Map.copyOf(text);
		this.digest = digest;
	}

	public static EvaluationArtifactBundle load() {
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
			return new EvaluationArtifactBundle(text,
					HexFormat.of().formatHex(digest.digest()));
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	public String manifest() { return get("artifact-manifest-v1.json"); }
	public String candidateSchema() { return get("candidate-output-schema-v1.json"); }
	public String candidateSystem() { return get("candidate-system-v1.txt"); }
	public String judgeSchema() { return get("judge-output-schema-v1.json"); }
	public String judgeSystem() { return get("judge-system-v1.txt"); }
	public String syntheticCorpus() { return get("synthetic-corpus-v1.json"); }
	public String digest() { return this.digest; }

	private String get(String name) {
		String value = this.text.get(name);
		if (value == null) {
			throw new IllegalStateException("missing loaded artifact: " + name);
		}
		return value;
	}

	private static byte[] resource(String file) {
		try (InputStream input = EvaluationArtifactBundle.class.getClassLoader()
				.getResourceAsStream(ROOT + file)) {
			if (input == null) {
				throw new IllegalStateException("missing evaluation artifact: " + file);
			}
			return input.readAllBytes();
		}
		catch (IOException failure) {
			throw new IllegalStateException("cannot read evaluation artifact: " + file, failure);
		}
	}
}
