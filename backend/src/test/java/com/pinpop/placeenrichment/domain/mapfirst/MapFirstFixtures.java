package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class MapFirstFixtures {
	static final Instant NOW = Instant.parse("2026-10-04T12:00:00Z");
	static final TargetProfile TARGET = target("예시카페 성수점", "성수점");
	static final String PLACE = "12345";
	static final String BODY = """
			# 카카오맵 본문
			## 장소 기본정보
			예시카페 성수점
			주소 서울 성동구 예시로 7
			메뉴 **아메리카노** 5,000원
			주차 불가
			영업시간 매일 10:00~20:00
			## 리뷰
			조용한 분위기, 혼자 방문하기 좋음
			""";
	private MapFirstFixtures() { }
	static TargetProfile target(String name, String branch) {
		return new TargetProfile(new Target(name, "서울 성동구 예시로 7 2층", null, "음식점", NOW), branch);
	}
	static KakaoMapEvidence.Capture capture() { return KakaoMapEvidence.capture(PLACE, mapReply(BODY)); }
	static BasicBatch mapReply(String body) {
		URI url = KakaoMapEvidence.placeUrl(PLACE);
		return new BasicBatch(List.of(new ProviderResult(url, url, null, null, "예시카페 성수점", body, SourceCoverage.FULL)), List.of());
	}
	static SearchSource source(String id, int order, String title, String body) {
		return source(id, order, title, body, null, null, PageKind.DETAIL);
	}
	static SearchSource source(String id, int order, String title, String body,
			String date, String score, PageKind kind) {
		return new SearchSource(new SourceDocument(id, URI.create("https://example.test/" + id), title, body, date, order,
				score == null ? null : new BigDecimal(score)), kind, SourceTier.OTHER, SourceCoverage.FULL, ExplicitIdentity.none());
	}
	static SourceAcquisition acquired(SearchSource source) {
		URI url = source.document().url();
		return completeSuccess(TARGET, source, new ProviderResult(url, url, null, null,
				source.document().title(), source.document().text(), SourceCoverage.FULL), ExtractDepth.BASIC, List.of());
	}
	static CandidateFact fact(String id, Field field, String value, String source, String quote) {
		return new CandidateFact(id, field, value, List.of(new EvidenceLocator(source, quote)));
	}
	static List<CandidateFact> mapFacts(boolean keyword) {
		var facts = new java.util.ArrayList<>(List.of(
				fact("m", Field.MENU, "아메리카노", KakaoMapEvidence.BASIC_SOURCE, "아메리카노"),
				fact("p", Field.PRICE, "아메리카노 5,000원", KakaoMapEvidence.BASIC_SOURCE, "아메리카노 5,000원"),
				fact("k", Field.PARKING, "주차 불가", KakaoMapEvidence.BASIC_SOURCE, "주차 불가"),
				fact("h", Field.BUSINESS_HOURS, "매일 10:00~20:00", KakaoMapEvidence.BASIC_SOURCE, "매일 10:00~20:00")));
		if (keyword) facts.add(fact("kw", Field.FEATURE_REVIEW, "혼자 방문하기 좋음", KakaoMapEvidence.REVIEW_SOURCE, "혼자 방문하기 좋음"));
		return facts;
	}
	static ModelOutput output(List<CandidateFact> facts) {
		return new ModelOutput(MapFirstCompletionPolicy.candidate(facts), List.of(), List.of(), List.of());
	}
	static ConflictAlternative alt(String value, String source, String quote) {
		return new ConflictAlternative(value, new EvidenceLocator(source, quote));
	}
	static MapFirstSelectionRecovery.Evaluation evaluation(String id, String name, String branch, String status,
			String kind, boolean usable, String quote) {
		return new MapFirstSelectionRecovery.Evaluation(id, status, kind, usable, name, branch,
				quote == null ? List.of() : List.of(new EvidenceLocator(id, quote)), "합성 선택 근거");
	}
	static MapFirstSelectionRecovery.Reply reply(List<MapFirstSelectionRecovery.Evaluation> evaluations, String... selected) {
		return new MapFirstSelectionRecovery.Reply(evaluations, List.of(selected), "합성 선택");
	}
}
