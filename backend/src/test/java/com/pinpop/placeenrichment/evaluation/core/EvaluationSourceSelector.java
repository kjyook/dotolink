package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Deterministic, meaning-free Search selection. Tavily ranking remains the relevance signal. */
public final class EvaluationSourceSelector {
	public static final String VERSION = "search-source-selector.v2";

	public Selection select(List<SourceDocument> searchResults) {
		require(searchResults != null && searchResults.size() <= SEARCH_RESULT_CAP,
				"Search result cap exceeded");
		List<SourceDocument> ordered = searchResults.stream()
				.sorted(Comparator.comparingInt(SourceDocument::providerOrder)
						.thenComparing(SourceDocument::sourceId))
				.toList();
		List<SourceDocument> selected = new ArrayList<>();
		Set<String> urls = new HashSet<>();
		Set<String> bodies = new HashSet<>();
		for (SourceDocument source : ordered) {
			String url = canonicalUrl(source.url());
			String body = bodyDigest(source);
			boolean newUrl = !urls.contains(url);
			boolean newBody = body == null || !bodies.contains(body);
			if (newUrl && newBody) {
				selected.add(source);
				urls.add(url);
				if (body != null) {
					bodies.add(body);
				}
			}
			if (selected.size() == FLASH_SOURCE_CAP) {
				break;
			}
		}
		List<SourceDocument> flash = List.copyOf(selected);
		return new Selection(flash, flash.stream().limit(EXTRACT_SOURCE_CAP).toList());
	}

	static String canonicalUrl(URI input) {
		try {
			String query = input.getRawQuery();
			String retained = query == null ? null : java.util.Arrays.stream(query.split("&"))
					.filter(part -> {
						String key = part.contains("=") ? part.substring(0, part.indexOf('=')) : part;
						String lower = key.toLowerCase(Locale.ROOT);
						return !lower.startsWith("utm_") && !Set.of("fbclid", "gclid").contains(lower);
					})
					.sorted()
					.collect(java.util.stream.Collectors.joining("&"));
			if (retained != null && retained.isEmpty()) {
				retained = null;
			}
			int port = input.getPort();
			if (("http".equalsIgnoreCase(input.getScheme()) && port == 80)
					|| ("https".equalsIgnoreCase(input.getScheme()) && port == 443)) {
				port = -1;
			}
			String path = input.getRawPath() == null || input.getRawPath().isEmpty()
					? "/" : input.getRawPath();
			return new URI(input.getScheme().toLowerCase(Locale.ROOT), null,
					input.getHost().toLowerCase(Locale.ROOT), port, path, retained, null).toASCIIString();
		}
		catch (URISyntaxException impossible) {
			throw new IllegalArgumentException("cannot canonicalize source URL", impossible);
		}
	}

	static String bodyDigest(SourceDocument source) {
		return source.text().isBlank() ? null : digest(source.text());
	}

	private static String digest(String value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	public record Selection(List<SourceDocument> flashSources,
			List<SourceDocument> extractTargets) {
		public Selection {
			flashSources = List.copyOf(flashSources);
			extractTargets = List.copyOf(extractTargets);
			require(flashSources.size() <= FLASH_SOURCE_CAP, "Flash source cap exceeded");
			require(extractTargets.size() <= EXTRACT_SOURCE_CAP, "Extract source cap exceeded");
			require(flashSources.containsAll(extractTargets),
					"Extract targets must be selected Search sources");
		}
	}
}
