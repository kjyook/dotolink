package com.pinpop.placeenrichment.domain.research;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Bounded, transient layout selection before links and element ownership are flattened. */
final class SearchBodyRegions {

	private static final Pattern TAG = Pattern.compile("(?s)<!--.*?-->|</?([A-Za-z][A-Za-z0-9-]*)\\b[^>]*>");
	private static final Pattern ATTRIBUTE = Pattern.compile("(?i)\\b(id|class|role)\\s*=\\s*[\"']([^\"']*)[\"']");
	private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+)$");
	private static final Pattern LINK_CARD = Pattern.compile(
			"^\\s*(?:#{1,6}\\s+|[-*+]\\s+)?\\[([^\\]\\n]+)\\]\\(([^\\s\\n]+)\\)\\s*$");

	private SearchBodyRegions() {
	}

	static Selected select(String raw, String sourceUrl, String targetName, String sourceTitle) {
		Selected html = html(raw);
		String[] lines = html.text().split("\n", -1);
		List<String> kept = new ArrayList<>();
		boolean ancillary = false;
		boolean foreignTitle = sourceTitle != null && !containsTarget(sourceTitle, targetName)
				&& sourceTitle.matches(".*(?:숙소|게스트하우스|호텔|펜션|에어비앤비|뉴스레터).*");
		for (String line : lines) {
			String plain = SearchSourceText.visible(line).strip();
			String label = plain.replaceFirst("^(?:#{1,6}\\s*|[-*+]\\s*)", "");
			boolean articleStart = label.matches("본문|본문 내용|리뷰 본문")
					&& HEADING.matcher(plain).matches();
			if (articleStart) ancillary = false;
			if (ancillaryLabel(label)) ancillary = true;
			var card = LINK_CARD.matcher(line);
			boolean externalCard = card.matches() && differentDocument(sourceUrl, card.group(2))
					&& (HEADING.matcher(line.strip()).matches()
							|| card.group(1).length() > 16
							&& card.group(1).matches(".*(?:카페|맛집|숙소|호텔|여행|추천|뉴스|기사|후기).*") );
			if (ancillary || externalCard || foreignTitle && !containsTarget(plain, targetName)) {
				kept.add("## 제외된 출처 구역");
			}
			else {
				kept.add(line);
			}
		}
		return new Selected(targetBlocks(kept, targetName), html.truncated());
	}

	private static String targetBlocks(List<String> lines, String targetName) {
		boolean targetHeading = lines.stream().anyMatch(line -> HEADING.matcher(line).matches()
				&& containsTarget(SearchSourceText.visible(line), targetName));
		if (!targetHeading) return String.join("\n", lines);
		List<String> result = new ArrayList<>();
		int targetLevel = 0;
		boolean selected = false;
		for (String line : lines) {
			var heading = HEADING.matcher(line);
			if (heading.matches()) {
				String label = SearchSourceText.visible(heading.group(2)).strip();
				int level = heading.group(1).length();
				if (containsTarget(label, targetName)) {
					selected = true;
					targetLevel = level;
				}
				else if (!topic(label) && (level <= targetLevel || label.matches(".*(?:카페|식당|본점|지점|숙소).*"))) {
					selected = false;
				}
			}
			result.add(selected ? line : "");
		}
		return String.join("\n", result);
	}

	private static boolean topic(String label) {
		return label.matches("(?:본문|본문 내용|리뷰 본문|메뉴.*|대표 메뉴|시그니처.*|인기 메뉴|가격.*|주차.*|위치.*|주소.*|영업.*|운영.*|분위기.*|공간.*|인테리어.*|커피|디저트|맛|서비스|방문 후기|후기|총평|추천 이유|특징)");
	}

	private static boolean ancillaryLabel(String label) {
		return label.matches("(?i)(?:관련\\s*(?:글|기사|게시물)|최신\\s*(?:글|기사|게시물)|인기\\s*(?:글|기사|게시물)|추천\\s*(?:글|기사|게시물)|추가 정보|뉴스레터|구독 안내|댓글|태그)(?:\\s.*)?")
				|| label.matches("(?i)(?:related (?:posts|articles)|recent posts|popular posts|newsletter|subscribe|comments)(?:\\s.*)?")
				|| label.matches(".*(?:메일로 보내드려요|뉴스레터를 구독|이메일로 받아보세요).*");
	}

	private static boolean containsTarget(String value, String target) {
		return target != null && !identity(target).isEmpty() && identity(value).contains(identity(target));
	}

	private static String identity(String text) {
		return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
	}

	private static boolean differentDocument(String source, String destination) {
		try {
			URI base = URI.create(source);
			URI target = base.resolve(destination);
			return !java.util.Objects.equals(base.getHost(), target.getHost())
					|| !java.util.Objects.equals(base.getPath(), target.getPath());
		}
		catch (IllegalArgumentException ignored) {
			return true;
		}
	}

	private static Selected html(String raw) {
		var matcher = TAG.matcher(raw);
		List<Element> tags = new ArrayList<>();
		while (matcher.find()) {
			if (tags.size() == 4_096) return new Selected("", true);
			String name = matcher.group(1);
			tags.add(new Element(matcher.start(), matcher.end(), name == null ? "!" : name.toLowerCase(Locale.ROOT), matcher.group()));
		}
		if (tags.isEmpty()) return new Selected(raw, false);
		int primary = tags.stream().anyMatch(tag -> knownBody(tag.raw())) ? 3
				: tags.stream().anyMatch(tag -> tag.name().equals("article")) ? 2
				: tags.stream().anyMatch(tag -> tag.name().equals("main")) ? 1 : 0;
		List<Frame> stack = new ArrayList<>();
		StringBuilder result = new StringBuilder();
		int cursor = 0;
		for (Element tag : tags) {
			boolean allowed = allowed(stack, primary);
			if (allowed) result.append(raw, cursor, tag.start());
			cursor = tag.end();
			if (tag.name().equals("!")) continue;
			boolean closing = tag.raw().startsWith("</");
			if (closing) {
				for (int index = stack.size() - 1; index >= 0; index--) {
					if (stack.get(index).name().equals(tag.name())) {
						stack.subList(index, stack.size()).clear();
						break;
					}
				}
				if (allowed && tag.name().matches("h[1-6]|p|div|section|article|main|li|tr|aside|nav|footer")) result.append('\n');
			}
			else if (!tag.name().matches("br|hr|img|input|meta|link|source|wbr|area|base|embed|param") && !tag.raw().endsWith("/>")) {
				if (stack.size() == 128) return new Selected("", true);
				boolean selected = primary == 3 ? knownBody(tag.raw())
						: primary == 2 ? tag.name().equals("article") : tag.name().equals("main");
				stack.add(new Frame(tag.name(), selected, excluded(tag)));
				if (allowed(stack, primary)) {
					if (tag.name().matches("h[1-6]")) result.append('\n').append("#".repeat(tag.name().charAt(1) - '0')).append(' ');
					else if (tag.name().matches("p|div|section|article|main|li|tr")) result.append('\n');
				}
			}
			else if (allowed) result.append('\n');
		}
		if (allowed(stack, primary)) result.append(raw.substring(cursor));
		return new Selected(result.toString(), false);
	}

	private static boolean allowed(List<Frame> stack, int primary) {
		return stack.stream().noneMatch(Frame::excluded)
				&& (primary == 0 || stack.stream().anyMatch(Frame::selected));
	}

	private static boolean knownBody(String tag) {
		return attributes(tag).matches(".*\\b(?:contents_style|se-main-container|postviewarea)\\b.*");
	}

	private static boolean excluded(Element tag) {
		return tag.name().matches("aside|nav|footer|header|script|style|form|button")
				|| attributes(tag.raw()).matches(".*\\b(?:sidebar|navigation|newsletter|related[-_a-z]*|list_recent|list_sidebar|comments?|toolbar|advertisement)\\b.*");
	}

	private static String attributes(String tag) {
		var matcher = ATTRIBUTE.matcher(tag);
		StringBuilder result = new StringBuilder();
		while (matcher.find()) result.append(matcher.group(2).toLowerCase(Locale.ROOT)).append(' ');
		return result.toString();
	}

	record Selected(String text, boolean truncated) { }
	private record Element(int start, int end, String name, String raw) { }
	private record Frame(String name, boolean selected, boolean excluded) { }
}
