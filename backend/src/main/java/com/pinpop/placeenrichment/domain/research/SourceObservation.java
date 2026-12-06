package com.pinpop.placeenrichment.domain.research;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A bounded, attributed statement that a source contains a description/review, not that it is true. */
public final class SourceObservation {

	private static final String REVIEW_SUFFIX = "」라는 후기";

	private static final String DESCRIPTION_SUFFIX = "」라는 소개";

	private SourceObservation() {
	}

	static List<ResearchFact.SignatureFeature> fromLine(String raw, String targetName) {
		String plain = SearchSourceText.visible(raw).replaceFirst("^\\s*(?:>\\s*|[-*+]\\s*|#{1,6}\\s*)+", "")
				.replaceAll("[\\p{Zs}\\t]+", " ").trim();
		if (plain.contains("[") || plain.contains("]") || plain.matches(".*[|│┃#].*")
				|| plain.contains("@")
				|| plain.matches(".*[<>={}].*")
				|| plain.matches(".*(?:옆 가게|옆가게|다른 가게|다른 지점|맞은편|인근 매장|근처 추천|로그인|회원가입|공유하기|카테고리|본문 바로가기).*")
				|| plain.startsWith("#")) {
			return List.of();
		}
		List<ResearchFact.SignatureFeature> values = new ArrayList<>();
		// Split only at complete sentence endings, never at commas or a size boundary.
		String namePattern = targetName.codePoints().filter(cp -> !Character.isWhitespace(cp))
				.mapToObj(cp -> java.util.regex.Pattern.quote(new String(Character.toChars(cp))) + "\\s*")
				.collect(java.util.stream.Collectors.joining());
		for (String sentence : SearchSourceText.SENTENCE_BREAK.split(plain)) {
			if (sentence.matches(".*(?:…|\\.{2,}).*")
					|| SearchSourceText.needsContinuation(sentence)
					|| sentence.matches("^[\"'“‘].*[\"'”’]\\s*의\\s*(?:첫|두|세|또 다른).*")) {
				continue;
			}
			String text = targetClause(sentence.strip(), namePattern);
			String withoutName = namePattern.isEmpty() ? text : text.replaceAll(namePattern, "");
			String compact = text.replaceAll("\\s+", "");
			if (withoutName.matches(".*[0-9].*")
					|| compact.matches(".*(?:비밀번호|작성자이외|이용이제한|서비스종료|서비스이용|서비스로보답|악성코드|게시중단|신고접수|네이버블로그에서작성|링크를클릭).*")
					|| compact.matches("(?:입수하고)?방문(?:했어|했습니다|했어요)[.!]?")
					|| compact.matches(".*(?:방문해주세요|이용해주세요|많이찾아주세요).*")
					|| compact.matches(".*(?:주차|영업|운영시간|라스트오더|휴무|예약|가격|금액|요금|할인|쿠폰|총액|결제|원부터|만원|천원|구독|프롬프트|지시를|로그인|다이닝코드|다코점수|회원분|더보기|비슷한맛집|내주변|내가저장|리뷰서비스|수집된리뷰|찾아보세요|맛집탐방|맛집들이|음식점들이|가게들이|식당들이|식당이많|음식점이많|가게가생각|아래사진|사진을참고|메뉴판이다).*")
					|| !text.matches(".*(?:메뉴|요리|음식|맛|분위기|한옥|인테리어|공간|테라스|뷰|다이닝|레스토랑|카페|와인|전통주|김치|파스타|오마카세|샌드위치|디저트|커피|서비스|친절|체험|클래스|방문).*")
					|| !text.matches(".*(?:[.!。]|[가-힣]요|습니다|합니다|있다|없다|했다|였다|었다|았다|한다|된다|좋다|많다|같다|[가-힣]음|[가-힣]함|레스토랑|다이닝|와인바|카페|맛집|공간)$")
					|| text.matches(".*(?:\\s다|보다|마다)$")
					|| text.length() < 7) {
				continue;
			}
			boolean review = text.matches(".*(?:맛있|맛없|맛좋|맛도|맛이|맛도리|맛났|좋|아쉽|아쉬|별로|느꼈|느낌|친절|불친절|추천|먹었|먹는|다녀|방문했|주문했|분위기|멋|만족|재미|재밌|장점|생각하면|오케이|무난|평범|느끼|기름|탱글|쾌적|훌륭|압도|양이).*");
			String label = "「" + text + (review ? REVIEW_SUFFIX : DESCRIPTION_SUFFIX);
			if (label.getBytes(StandardCharsets.UTF_8).length <= 128) {
				try {
					values.add(new ResearchFact.SignatureFeature(label, ResearchFact.Predicate.HAS));
				}
				catch (IllegalArgumentException invalidText) {
					// Skip this observation only; never retain invalid controls or truncated text.
				}
			}
		}
		return List.copyOf(values);
	}

	private static String targetClause(String text, String namePattern) {
		if (text.getBytes(StandardCharsets.UTF_8).length <= 102 || namePattern.isEmpty()) {
			return text;
		}
		var subject = java.util.regex.Pattern.compile(namePattern + "(?:에서는|에는|은|는)\\s*").matcher(text);
		if (!subject.find()) {
			return text;
		}
		String prefix = text.substring(0, subject.start());
		if (!prefix.isBlank() && (!prefix.matches(".*에\\s*(?:자리한|위치한|있는)\\s*$")
				|| prefix.matches(".*(?:만약|경우|과거|예전|다른|옆|아니|않|때|라면|모르).*$"))) {
			return text;
		}
		// Retain an exact contiguous, complete predicate clause about the already matched target.
		return text.substring(subject.end()).strip();
	}

	public static boolean isObservation(ResearchFact.SignatureFeature value) {
		return value.predicate() == ResearchFact.Predicate.HAS && value.label().startsWith("「")
				&& (value.label().endsWith(REVIEW_SUFFIX) || value.label().endsWith(DESCRIPTION_SUFFIX));
	}

	public static String keyword(ResearchFact.SignatureFeature value) {
		if (!isObservation(value)) {
			return value.label();
		}
		String label = value.label();
		String suffix = label.endsWith(REVIEW_SUFFIX) ? REVIEW_SUFFIX : DESCRIPTION_SUFFIX;
		String observation = label.substring(1, label.length() - suffix.length());
		if (observation.matches(".*(?:분위기|한옥|인테리어|테라스|공간|뷰).*$")) {
			return "공간·분위기";
		}
		if (observation.matches(".*(?:메뉴|요리|다이닝|김치|파스타|오마카세|샌드위치|디저트|전통주).*$")) {
			return "메뉴 소개";
		}
		return label.endsWith(REVIEW_SUFFIX) ? "방문 후기" : "장소 소개";
	}
}
