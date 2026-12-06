package com.pinpop.placeenrichment.domain.research;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Search-only layout recovery; the adapter checks raw channel byte bounds first. */
final class SearchSourceText {

	static final Pattern SENTENCE_BREAK = Pattern.compile(
			"(?<=[.!。])\\s+|(?<=(?:합니다|습니다|입니다|있다|없다|했다|였다|었다|았다|한다|된다|좋다|많다|같다|[가-힣]요))\\s+(?=[가-힣A-Za-z])");

	private static final int MAX_UNITS = 4_096;

	private SearchSourceText() {
	}

	static Prepared prepare(String raw, String sourceUrl) {
		return prepare(raw, sourceUrl, null, null);
	}

	static Prepared prepare(String raw, String sourceUrl, String targetName, String sourceTitle) {
		SearchBodyRegions.Selected selected = SearchBodyRegions.select(raw, sourceUrl, targetName, sourceTitle);
		String host = URI.create(sourceUrl).getHost();
		boolean naverBlog = "blog.naver.com".equalsIgnoreCase(host)
				|| "m.blog.naver.com".equalsIgnoreCase(host);
		String[] lines = selected.text().replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
		List<Unit> units = new ArrayList<>();
		boolean code = false;
		boolean notice = false;
		boolean truncated = selected.truncated() || lines.length > MAX_UNITS;
		for (int index = 0; index < Math.min(lines.length, MAX_UNITS); index++) {
			String line = lines[index];
			String trimmed = line.strip();
			String plain = visible(line);
			List<Unit> next = new ArrayList<>();
			if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
				code = !code;
				next.add(new Unit(trimmed, index, true));
			}
			else if (code) {
				continue;
			}
			else if (articleStart(line, plain)) {
				notice = false;
				next.add(new Unit(plain, index, true));
			}
			else if (notice || noticeStart(plain, naverBlog)) {
				notice = true;
				next.add(new Unit("", index, true));
			}
			else if (trimmed.startsWith("{\"") || trimmed.startsWith("[{\"")) {
				next.add(new Unit("", index, true));
			}
			else if (plain.matches("[\\s|:—-]*")) {
				next.add(new Unit("", index, !plain.isBlank()));
			}
			else if (bytes(plain) > 1_024) {
				// Recover whole sentences/cells before the shared per-line byte guard.
				String[] cells = plain.strip().startsWith("|") && plain.strip().endsWith("|")
						? plain.split("\\|", -1) : new String[] { plain };
				for (String cell : cells) {
					for (String sentence : SENTENCE_BREAK.split(cell)) {
						if (!sentence.isBlank()) {
							next.add(new Unit(sentence, index, true));
						}
					}
				}
			}
			else {
				next.add(new Unit(plain, index, structured(plain)));
			}
			int remaining = MAX_UNITS - units.size();
			units.addAll(next.subList(0, Math.min(remaining, next.size())));
			if (next.size() > remaining) {
				truncated = true;
				break;
			}
		}
		StringBuilder result = new StringBuilder();
		boolean rejected = false;
		for (int index = 0; index < units.size(); index++) {
			Unit first = units.get(index);
			String text = first.text();
			if (!first.hardBoundary() && needsContinuation(text)) {
				String joined = text.strip();
				int nonempty = 1;
				for (int cursor = index + 1; cursor < units.size(); cursor++) {
					Unit next = units.get(cursor);
					if (next.hardBoundary() || next.physicalLine() - first.physicalLine() >= 16) {
						break;
						}
					if (next.text().isBlank()) {
						continue;
					}
					String part = next.text().strip();
					if (++nonempty > 8 || bytes(joined) + bytes(part) + 1 > 4_096
							|| part.matches("^(?:그런데|한편|다음으로|다른 가게|다른 지점)\\b.*")) {
						break;
					}
					joined += " " + part;
					if (completeSentence(joined)) {
						text = joined;
						index = cursor;
						break;
					}
				}
			}
			rejected |= bytes(text) > 1_024;
			result.append(text).append('\n');
		}
		return new Prepared(result.toString(), rejected, truncated);
	}

	static String visible(String line) {
		return line.replaceAll("!\\[[^\\]\\r\\n]*\\]\\([^\\r\\n]*?\\)", "")
				.replaceAll("\\[([^\\]\\r\\n]+)\\]\\([^\\s]*?\\)", "$1")
				.replaceAll("https?://[^\\s)]+", "")
				.replaceAll("</?[A-Za-z][^>\\r\\n]*>", "")
				.replace("&nbsp;", " ").replace("&amp;", "&")
				.replace("\u200b", "").replace("\ufeff", "")
				.replace("**", "").replace("__", "");
	}

	static boolean needsContinuation(String value) {
		String text = value.strip();
		if (text.isEmpty() || completeSentence(text)) {
			return false;
		}
		return text.matches(".*(?:은|는|을|를|의|에서|하고|하며|라는|다는|있는|없는|위치한|자리한|소식을)$")
				|| text.startsWith("알고보니 ") || text.startsWith("알고 보니 ");
	}

	private static boolean completeSentence(String text) {
		return text.matches(".*(?:[.!。]|[가-힣]요|습니다|합니다|있다|없다|했다|였다|었다|았다|한다|된다|좋다|많다|같다)$")
				&& !text.matches(".*(?:…|\\.{2,})$");
	}

	private static boolean structured(String text) {
		String plain = text.strip();
		return plain.matches("^(?:#{1,6}\\s.*|[-*+>]\\s.*|[0-9]+[.)]\\s.*)")
				|| plain.matches(".*[|│┃:：].*")
				|| plain.matches(".*[0-9].*")
				|| plain.matches("(?:전체\\s*메뉴|메뉴(?:판| 및 가격)?|대표 메뉴|인기 메뉴|시그니처 메뉴|주문 메뉴|영업시간|운영시간|주차|주소|위치|댓글.*)");
	}

	private static boolean articleStart(String raw, String plain) {
		return plain.strip().matches("^#{1,6}\\s*(?:본문|본문 내용|리뷰 본문)$")
				|| raw.matches(".*<(?:div|article)\\s[^>]*(?:id=[\"']postViewArea[\"']|class=[\"']se-main-container[\"'])[^>]*>.*");
	}

	private static boolean noticeStart(String line, boolean naverBlog) {
		String plain = line.replaceFirst("^\\s*(?:#{1,6}\\s*|[-*+]\\s*)", "").strip();
		return plain.matches("(?i)(?:사업자(?:등록)?번호|통신판매업(?:신고)?|Copyright\\b|©|개인정보\\s*(?:처리방침|취급방침)|서비스 이용약관).*")
				|| plain.matches(".*근처 추천 (?:식당|카페).*")
				|| plain.matches("(?i)(?:추천 페이지|추천 게시물|More posts from|You (?:might|may) also like).*")
				|| plain.matches(".*(?:악성코드가 포함되어|작성자 이외의 방문자|안전한 서비스 이용을 위해 비밀번호).*")
				|| naverBlog && plain.matches("(?i).*(?:RSS\\s*[12]\\.0|ATOM\\s*0\\.3|글 보내기 서비스|네이버 여행 서비스|네이버 블로그에서 작성된 게시글).*");
	}

	private static int bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8).length;
	}

	record Prepared(String text, boolean rejected, boolean truncated) {
	}

	private record Unit(String text, int physicalLine, boolean hardBoundary) {
	}
}
