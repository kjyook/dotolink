package com.pinpop.placeenrichment.domain.research;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Selects the place's own hours section before parsing; never fetches or invents missing text. */
public final class KakaoPlacePageText {

	private static final Pattern HOURS = Pattern.compile(
			"^(?:영업\\s*시간|상세 영업시간|영업정보|운영시간)(?:\\s*[:：].*)?$");

	private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+.*$");

	private KakaoPlacePageText() {
	}

	public static Selection select(String raw) {
		String[] physical = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
		List<String> own = new ArrayList<>();
		boolean truncated = physical.length > 4_096;
		int opener = -1;
		int level = 0;
		for (int index = 0; index < Math.min(physical.length, 4_096); index++) {
			String line = SearchSourceText.visible(physical[index]).strip();
			String label = label(line);
			if (ancillary(label)) {
				break;
			}
			if (opener < 0 && hoursLabel(line)) {
				opener = own.size();
				var heading = HEADING.matcher(line);
				level = heading.matches() ? heading.group(1).length() : 0;
			}
			own.add(line);
		}
		String identity = String.join("\n", own);
		if (opener < 0) {
			// A shell is evidence about collection, not evidence that a place has no hours.
			boolean shell = raw.contains("카카오맵 본문")
					&& (raw.contains("본문 바로가기") || raw.contains("서비스 이용정보"))
					&& !identity.contains("장소명") && !identity.contains("주소");
			return new Selection(identity, identity, false, shell, truncated);
		}
		List<String> hours = new ArrayList<>();
		String first = own.get(opener);
		// Normalize an unlabeled visual heading, but preserve an inline/table opener's value.
		hours.add(HOURS.matcher(label(first)).matches() && !first.contains(":")
				&& !first.contains("：") && !first.contains("|") ? "## 영업정보" : first);
		int meaningful = 0;
		int cursor = opener + 1;
		for (; cursor < own.size(); cursor++) {
			String line = own.get(cursor);
			String label = label(line);
			var heading = HEADING.matcher(line);
			if (sectionEnd(label) || heading.matches() && level > 0
					&& heading.group(1).length() <= level && !hoursLabel(line)) {
				break;
			}
			if (cursor - opener > 512) {
				truncated = true;
				break;
			}
			if (line.isBlank() || uiNoise(label) || line.matches("[-=]{2,}")) {
				continue;
			}
			if (meaningful++ == 64) {
				truncated = true;
				break;
			}
			hours.add(line);
		}
		String selected = String.join("\n", hours);
		String section = String.join("\n", own.subList(opener, cursor));
		boolean collapsed = !selected.matches("(?s).*([월화수목금토일](?:요일)?|매일|평일|주말).*\\d{1,2}:\\d{2}.*")
				&& (section.matches("(?s).*(?:영업 중|영업중|영업 종료|영업종료).*\\d{1,2}:\\d{2}.*")
						|| section.contains("펼치기") && hours.size() == 1);
		return new Selection(identity, selected, true, collapsed, truncated);
	}

	static boolean uiNoise(String label) {
		return label.matches("(?:펼치기|접기|더보기|수정제안|영업정보 수정|영업 중|영업중|영업 종료|영업종료|영업 전|영업전)")
				|| label.matches("(?:영업 중|영업중|영업 종료|영업종료|영업 전|영업전)?\\s*\\d{1,2}:\\d{2}\\s*(?:까지|부터)");
	}

	private static boolean hoursLabel(String line) {
		return HOURS.matcher(label(line)).matches()
				|| line.matches("^\\|\\s*(?:영업시간|영업 정보|영업정보|운영시간)\\s*\\|.*");
	}

	private static String label(String line) {
		return line.replaceFirst("^\\s*(?:#{1,6}\\s*|[-*>]\\s*)", "").strip();
	}

	private static boolean sectionEnd(String label) {
		return ancillary(label) || label.matches("(?:URL|주소|전화|연락처|인증 매장|매장 정보|장소 기본 정보|시설정보|주차|결제|태그|메뉴|메뉴 목록)(?:\\s*[:：].*)?");
	}

	private static boolean ancillary(String label) {
		return label.matches("(?:시간별 방문자 데이터|방문 후기를 남겨주세요!?|전체 후기/평점|후기(?: 목록)?|블로그 리뷰|블로그 목록|서비스 이용정보|기타 메뉴)")
				|| label.matches(".*(?:검색|친구공유) 랭킹")
				|| label.matches("(?:근처|주변|추천) 장소.*");
	}

	public record Selection(String identityText, String hoursText, boolean hoursSectionFound,
			boolean sourceIncomplete, boolean truncated) {
	}
}
