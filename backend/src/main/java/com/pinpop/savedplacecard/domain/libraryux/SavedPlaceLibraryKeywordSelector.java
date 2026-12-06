package com.pinpop.savedplacecard.domain.libraryux;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.FactKeyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5Keyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;

/** V6-first full selector (45) with one selected V5 group fill (5), capped at 50. */
public final class SavedPlaceLibraryKeywordSelector {

	private static final Comparator<V5SourceContext> CONTEXT_ORDER = Comparator
			.comparing(V5SourceContext::linkedAt).reversed()
			.thenComparing(context -> context.sourceId().toString(), Comparator.reverseOrder());

	private SavedPlaceLibraryKeywordSelector() { }

    /** Opt-in collections display only the chosen description group, without enrichment fill. */
    public static List<String> selectedInformation(com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation information) {
        if (information == null) return List.of();
        var seen = new HashSet<String>();
        return information.displayTexts().stream().filter(SavedPlaceLibraryKeywordSelector::eligible)
                .filter(value -> seen.add(SavedPlaceLibrarySearchNormalizer.normalize(value))).toList();
    }

    /** Neutral reader receives already-authorized, fresh enrichment; private values fill remaining slots. */
    public static List<String> neutral(List<String> enrichment,List<String> privateKeywords) {
        var seen=new HashSet<String>();
        return java.util.stream.Stream.concat(enrichment.stream(),privateKeywords.stream())
                .filter(SavedPlaceLibraryKeywordSelector::eligible)
                .filter(value->seen.add(SavedPlaceLibrarySearchNormalizer.normalize(value))).limit(50).toList();
    }

    /** The owned selected source precedes already-authorized fresh shared keywords. */
    public static List<String> sourceFirst(List<String> sourceKeywords, List<String> sharedKeywords) {
        return neutral(sourceKeywords, sharedKeywords);
    }

	public static List<String> select(
			UUID providerPlaceId,
			SavedPlaceLibraryKeywordPolicy.EnrichmentGraph enrichment,
			List<V5SourceContext> contexts) {
		List<String> v5 = selectedV5(contexts);
		List<String> v6 = SavedPlaceLibraryKeywordPolicy.terminalKeywords(
				providerPlaceId, enrichment).stream()
				.sorted(Comparator.comparingInt(FactKeyword::itemOrdinal)
						.thenComparingInt(FactKeyword::arrayOrdinal))
				.filter(keyword -> eligible(keyword.value()))
				.map(FactKeyword::value).toList();
		if (v6.isEmpty()) {
			return List.copyOf(v5.stream().limit(5).toList());
		}
		LinkedHashSet<String> values = new LinkedHashSet<>();
		v6.forEach(value -> {
					if (values.size() < 45) values.add(value);
				});
		int v5Count = 0;
		for (String value : v5) {
			if (v5Count == 5) break;
			v5Count += 1;
			values.add(value);
			if (values.size() == 50) break;
		}
		return List.copyOf(values);
	}

	private static List<String> selectedV5(List<V5SourceContext> contexts) {
		List<V5SourceContext> copy = List.copyOf(contexts);
		Set<UUID> sourceIds = new HashSet<>();
		V5SourceContext representative = null;
		for (V5SourceContext context : copy) {
			if (!sourceIds.add(context.sourceId())) throw invariant();
			Set<Integer> ordinals = new HashSet<>();
			for (V5Keyword keyword : context.keywords()) {
				if (!ordinals.add(keyword.ordinal()) || !eligibleOrBlank(keyword.value())) {
					throw invariant();
				}
			}
			if (context.representative()) {
				if (representative != null) throw invariant();
				representative = context;
			}
		}
		if (representative != null && hasEligible(representative)) return values(representative);
		return copy.stream().filter(context -> !context.representative())
				.filter(SavedPlaceLibraryKeywordSelector::hasEligible)
				.sorted(CONTEXT_ORDER).findFirst()
				.map(SavedPlaceLibraryKeywordSelector::values).orElseGet(List::of);
	}

	private static List<String> values(V5SourceContext context) {
		List<String> result = new ArrayList<>();
		context.keywords().stream().sorted(Comparator.comparingInt(V5Keyword::ordinal))
				.filter(keyword -> eligible(keyword.value()))
				.forEach(keyword -> result.add(keyword.value()));
		return List.copyOf(result);
	}

	private static boolean hasEligible(V5SourceContext context) {
		return context.keywords().stream().anyMatch(keyword -> eligible(keyword.value()));
	}

	private static boolean eligibleOrBlank(String value) {
		return SavedPlaceLibrarySearchNormalizer.normalize(value).isEmpty() || eligible(value);
	}

	private static boolean eligible(String value) {
		int bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
		return bytes >= 1 && bytes <= 64
				&& !SavedPlaceLibrarySearchNormalizer.normalize(value).isEmpty();
	}

	private static RuntimeException invariant() {
		return new SavedPlaceLibraryKeywordPolicy.StoredResultInvariantException();
	}
}
