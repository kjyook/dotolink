package com.pinpop.placeresolution.infrastructure.context;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.domain.context.SourceCaptionOwnershipV2;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.EvidenceOffsets;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Decision;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Outcome;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Reason;
import tools.jackson.databind.JsonNode;

/** Ground explicit roles independently of the model's role label. No date/knowledge inference. */
final class SourceEntryRoles {

	private static final Pattern SIDE = Pattern.compile("(?:또 하나|별도로|[’'\"]?도\\s*(?:오픈|준비))");
	private static final Pattern FUTURE = Pattern.compile("(?:오픈\\s*예정|개업\\s*예정|준비\\s*중)");
	private static final Pattern LISTED = Pattern.compile(
			"(?:^|\\n)\\s*(?:[①②③④⑤⑥⑦⑧⑨⑩➊➋➌➍➎➏➐➑➒➓]|(?:10|[1-9])[.)])\\s*");

	static RoleAnalysis validate(JsonNode root, String caption) {
		List<Mention> mentions = new ArrayList<>();
		JsonNode places = root.path("places");
		for (JsonNode node : root.path("nonCandidateMentions")) {
			String kind = node.path("kind").stringValue();
			String name = node.path("placeName").path("value").stringValue();
			String quote = node.path("placeName").path("evidenceQuote").stringValue();
			String role = node.path("roleEvidenceQuote").stringValue();
			String scope = node.path("scopeEvidenceQuote").stringValue();
			String related = node.path("relatedPlaceName").path("value").stringValue();
			if (!bounded(name, 512) || !bounded(quote, 1024) || !quote.contains(name)) continue;
			int start = bounded(role, 1024) && bounded(scope, 8192) && scope.contains(role)
					&& scope.contains(quote) ? caption.indexOf(scope) : -1;
			boolean exactScope = start >= 0 && caption.indexOf(scope, start + 1) < 0;
			if (!exactScope && "FORMER_NAME".equals(kind) && bounded(related, 512)) {
				GroundedRole grounded = groundedFormerRole(caption, name, related);
				if (grounded != null) {
					start = grounded.start();
					role = grounded.text();
					scope = grounded.text();
					exactScope = scope.contains(quote);
				}
			}
			if (!exactScope) continue;
			boolean primary = false;
			for (JsonNode place : places) {
				String candidate = place.path("placeName").path("value").stringValue();
				if (candidate != null && !candidate.equals(name) && (related == null || related.equals(candidate))) primary = true;
			}
			if (!primary) continue;
			boolean former = "FORMER_NAME".equals(kind) && bounded(related, 512) && !related.equals(name)
					&& scope.contains(related) && directionalRename(role, name, related)
					&& scope.contains(node.path("relatedPlaceName").path("evidenceQuote").asString("\u0000"));
			boolean future = "INCIDENTAL_FUTURE_PLACE".equals(kind) && related == null
					&& SIDE.matcher(role).find() && FUTURE.matcher(role).find() && role.contains(name)
					&& !LISTED.matcher(caption).find();
			if (!former && !future) continue;
			if (future) {
				// The model may quote the whole caption. Only the source-delimited aside is owned.
				int roleStart = start + scope.indexOf(role);
				int roleEnd = roleStart + role.length();
				int boundaryStart = previousBoundary(caption, roleStart);
				int boundaryEnd = nextBoundary(caption, roleEnd);
				String aside = caption.substring(boundaryStart, boundaryEnd);
				if (!aside.contains(quote) || hasOtherIdentity(aside, name, places)) continue;
				start = boundaryStart;
				scope = aside;
			}

			SourceContextSnapshot.MentionKind acceptedKind = SourceContextSnapshot.MentionKind.valueOf(kind);
			Mention accepted = new Mention(acceptedKind, name, related,
					ref(caption, start + scope.indexOf(name), name.length()), ref(caption, start + scope.indexOf(role), role.length()),
					ref(caption, start, scope.length()));
			mentions.add(accepted);

		}
		return new RoleAnalysis(List.copyOf(mentions), exclusions(caption, places, mentions));
	}

	private static Map<Integer, Reason> exclusions(String caption, JsonNode places, List<Mention> mentions) {
		Map<Integer, Reason> excluded = new HashMap<>();
		for (int index = 0; index < places.size(); index++) {
			JsonNode field = places.get(index).path("placeName");
			String name = field.path("value").stringValue();
			String quote = field.path("evidenceQuote").stringValue();
			if (name == null || quote == null) continue;
			List<Mention> eligible = mentions.stream()
					.filter(mention -> mention.name().equals(name))
					.toList();
			if (eligible.isEmpty()) continue;
			var occurrences = SourceCaptionOwnershipV2.copiedCandidates(caption, name, quote);
			if (occurrences.isEmpty()) continue;
			var futureScopes = eligible.stream()
					.filter(mention -> mention.kind() == SourceContextSnapshot.MentionKind.INCIDENTAL_FUTURE_PLACE)
					.map(mention -> bounds(mention.scope()))
					.toList();
			if (occurrences.stream().allMatch(ref -> futureScopes.stream().anyMatch(scope -> scope.contains(ref)))) {
				excluded.put(index, Reason.INCIDENTAL_FUTURE_PLACE);
			}
			for (Mention mention : eligible) {
				if (mention.kind() == SourceContextSnapshot.MentionKind.FORMER_NAME
						&& EvidenceOffsets.codePointSlice(caption, mention.scope().startCodePoint(),
								mention.scope().endCodePoint()).contains(quote)
						&& occurrences.stream().allMatch(bounds(mention.scope())::contains)) {
					excluded.put(index, Reason.FORMER_NAME);
				}
			}
		}
		return Map.copyOf(excluded);
	}

	private static GroundedRole groundedFormerRole(String caption, String former, String current) {
		for (int old = caption.indexOf(former); old >= 0; old = caption.indexOf(former, old + former.length())) {
			int next = caption.indexOf(current, old + former.length());
			if (next < 0) return null;
			int paragraphStart = caption.lastIndexOf("\n\n", old);
			paragraphStart = paragraphStart < 0 ? 0 : paragraphStart + 2;
			int paragraphEnd = caption.indexOf("\n\n", next + current.length());
			paragraphEnd = paragraphEnd < 0 ? caption.length() : paragraphEnd;
			String candidate = caption.substring(paragraphStart, paragraphEnd);
			if (bounded(candidate, 1024) && directionalRename(candidate, former, current)) {
				return new GroundedRole(paragraphStart, candidate);
			}
		}
		return null;
	}

	static Map<String, List<SourceCaptionOwnershipV2.Bounds>> incidentalNameScopes(
			List<SourceContextSnapshot.NonCandidateMention> mentions) {
		return mentions.stream().filter(m -> m.kind() == SourceContextSnapshot.MentionKind.INCIDENTAL_FUTURE_PLACE)
				.collect(Collectors.groupingBy(m -> m.placeName().value(),
						Collectors.mapping(m -> bounds(m.scopeLocator()), Collectors.toList())));
	}

	private static SourceCaptionOwnershipV2.Bounds bounds(CaptionEvidenceRef ref) {
		return new SourceCaptionOwnershipV2.Bounds(ref.startCodePoint(), ref.endCodePoint());
	}

	static void validateIncidentalNameScope(String caption, SourceContextSnapshot.NonCandidateMention mention) {
		var role = mention.roleLocator();
		var scope = mention.scopeLocator();
		var name = mention.placeName();
		var nameRef = name.evidenceRef();
		int roleStart = caption.offsetByCodePoints(0, role.startCodePoint());
		int roleEnd = caption.offsetByCodePoints(0, role.endCodePoint());
		String roleText = caption.substring(roleStart, roleEnd);
		if (scope.startCodePoint() != caption.codePointCount(0, previousBoundary(caption, roleStart))
				|| scope.endCodePoint() != caption.codePointCount(0, nextBoundary(caption, roleEnd))
				|| !bounds(scope).contains(new SourceCaptionOwnershipV2.Range(nameRef.startCodePoint(), nameRef.endCodePoint()))
				|| !name.value().equals(EvidenceOffsets.codePointSlice(caption, nameRef.startCodePoint(), nameRef.endCodePoint()))
				|| !roleText.contains(name.value()) || !SIDE.matcher(roleText).find() || !FUTURE.matcher(roleText).find()
				|| LISTED.matcher(caption).find()) {
			throw new IllegalArgumentException("invalid incidental name scope");
		}
	}

	private record GroundedRole(int start, String text) { }

	record Mention(SourceContextSnapshot.MentionKind kind, String name, String related,
			CaptionEvidenceRef nameRef, CaptionEvidenceRef role, CaptionEvidenceRef scope) { }
	record RoleAnalysis(List<Mention> mentions, Map<Integer, Reason> exclusions) {
		Set<Integer> excludedIndexes() { return exclusions.keySet(); }
		Reason reason(int index) { return exclusions.get(index); }
		boolean incidental(CaptionEvidenceRef ref) {
			return mentions.stream().filter(m -> m.kind() == SourceContextSnapshot.MentionKind.INCIDENTAL_FUTURE_PLACE)
					.anyMatch(m -> ref.startCodePoint() < m.scope().endCodePoint() && ref.endCodePoint() > m.scope().startCodePoint());
		}
		Map<String, List<SourceCaptionOwnershipV2.Bounds>> incidentalNameScopes() {
			return mentions.stream().filter(m -> m.kind() == SourceContextSnapshot.MentionKind.INCIDENTAL_FUTURE_PLACE)
					.collect(Collectors.groupingBy(Mention::name,
							Collectors.mapping(m -> bounds(m.scope()), Collectors.toList())));
		}

		List<SourceContextSnapshot.NonCandidateMention> persistedMentions(List<SourceContextSnapshot.Place> places) {
			List<SourceContextSnapshot.NonCandidateMention> result = new ArrayList<>();
			for (Mention mention : mentions) {
				String related = places.stream().filter(p -> p.identityContext().placeName().isPresent()
						&& p.identityContext().placeName().value().equals(mention.related())).map(SourceContextSnapshot.Place::placeContextId).findFirst().orElse(null);
				if (mention.kind() == SourceContextSnapshot.MentionKind.FORMER_NAME && related == null) continue;
				result.add(new SourceContextSnapshot.NonCandidateMention(mention.kind(),
						new SourceContextField(mention.name(), mention.nameRef(), List.of()), mention.role(), mention.scope(), related));
			}
			return List.copyOf(result);
		}
	}

	static SourceContextSnapshot.PlaceContextDetails withoutIncidentalDetails(SourceContextSnapshot.PlaceContextDetails details,
			RoleAnalysis roles, int modelIndex, String placeId, Consumer<Decision> decisions, java.util.function.ToIntFunction<Object> originalIndex) {
		var summary = details.summary();
		if (summary != null && summary.evidenceRefs().stream().anyMatch(roles::incidental)) {
			decisions.accept(new Decision(modelIndex, placeId, "/places/" + modelIndex + "/summary", Outcome.DROPPED, Reason.OUTSIDE_ENTRY));
			summary = null;
		}
		var keywords = retain(details.keywords(), k -> k.evidenceRef(), roles, modelIndex, placeId, "keywords", decisions, originalIndex);
		var items = retain(details.mentionedItems(), k -> k.evidenceRef(), roles, modelIndex, placeId, "mentionedItems", decisions, originalIndex);
		var hours = retain(details.businessHours(), k -> k.evidenceRef(), roles, modelIndex, placeId, "businessHours", decisions, originalIndex);
		boolean available = summary != null || !keywords.isEmpty() || !items.isEmpty();
		return new SourceContextSnapshot.PlaceContextDetails(available ? SourceContextSnapshot.PlaceContextStatus.AVAILABLE
				: details.status() == SourceContextSnapshot.PlaceContextStatus.AMBIGUOUS_ATTRIBUTION ? details.status()
				: SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE, summary, keywords, items, hours);
	}
	private static <T> List<T> retain(List<T> items, java.util.function.Function<T, CaptionEvidenceRef> reference,
			RoleAnalysis roles, int modelIndex, String placeId, String field, Consumer<Decision> decisions, java.util.function.ToIntFunction<Object> originalIndex) {
		List<T> result = new ArrayList<>();
		for (int index = 0; index < items.size(); index++) {
			T item = items.get(index);
			if (roles.incidental(reference.apply(item)))
				decisions.accept(new Decision(modelIndex, placeId, "/places/" + modelIndex + "/" + field + "/" + originalIndex.applyAsInt(item),
						Outcome.DROPPED, Reason.OUTSIDE_ENTRY));
			else result.add(item);
		}
		return List.copyOf(result);
	}
	private static boolean directionalRename(String role, String former, String current) {
		int old = role.indexOf(former), next = role.indexOf(current, Math.max(0, old + former.length()));
		if (old < 0 || next < 0) return false;
		String between = role.substring(old + former.length(), next);
		String after = role.substring(next + current.length());
		// An explicit new-name connective, or A→B naming change, proves direction; renovation alone does not.
		return (between.matches("(?s).*(?:새로운? 이름|새 상호|상호를|이름을).*" )
				&& after.matches("(?s)^[’'\"#\\s]*(?:으로|로).*"))
				|| (between.matches("(?s)^(?:에서|이|가|은|는)[\\s’'\"]*.*")
				&& after.matches("(?s)^[’'\"#\\s]*(?:으로|로)[\\s]*(?:이름|상호)[을를]?[\\s]*(?:변경|바[꿨뀌꾸]).*"))
				|| (between.matches("(?s)^(?:에서|이|가|은|는)[\\s’'\"#]*")
				&& after.matches("(?s)^[’'\"#\\s]*(?:으로|로)[\\s]*(?:재탄생|새로\\s*탄생).*"));
	}
	private static int previousBoundary(String caption, int before) {
		for (int i = before - 1; i >= 0; i--) if ("\n\r\u2800。!?".indexOf(caption.charAt(i)) >= 0) return i + 1;
		return 0;
	}
	private static int nextBoundary(String caption, int after) {
		for (int i = after; i < caption.length(); i++) if ("\n\r\u2800。!?".indexOf(caption.charAt(i)) >= 0) return i;
		return caption.length();
	}
	private static boolean hasOtherIdentity(String aside, String excluded, JsonNode places) {
		String withoutMention = aside.replace(excluded, "");
		for (JsonNode place : places) {
			String name = place.path("placeName").path("value").stringValue();
			if (name != null && !name.equals(excluded) && withoutMention.contains(name)) return true;
		}
		return false;
	}
	private static boolean bounded(String value, int cap) { return value != null && !value.isBlank() && value.getBytes(StandardCharsets.UTF_8).length <= cap; }
	private static CaptionEvidenceRef ref(String caption, int start, int length) {
		return new CaptionEvidenceRef(EvidenceChannel.CAPTION, caption.codePointCount(0, start), caption.codePointCount(0, start + length));
	}
}
