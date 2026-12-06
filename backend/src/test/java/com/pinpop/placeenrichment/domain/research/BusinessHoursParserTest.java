package com.pinpop.placeenrichment.domain.research;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.domain.research.ResearchFact.BusinessHours;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Citation;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Day;
import com.pinpop.placeenrichment.domain.research.ResearchFact.HoursStatus;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RetrievalMethod;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SourceKind;

class BusinessHoursParserTest {

	@Test
	void parsesProviderWeekdayTabsUnderBusinessInformationHeading() {
		var result = BusinessHoursParser.parse("""
				# 장소 정보
				소개 문장
				##### 영업정보
				영업 중
				월(09/14)

				09:30 ~ 18:30
				화(09/15)
				휴무
				##### 후기
				수 02:00-03:00
				""", citation());
		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).openIntervals())
			.containsExactly(new ResearchFact.Interval("09:30", "18:30", false));
		assertThat(hours.days().get(Day.TUE.ordinal()).status()).isEqualTo(HoursStatus.CLOSED);
		assertThat(hours.days().get(Day.WED.ordinal()).status()).isEqualTo(HoursStatus.NOT_STATED);
	}

	@Test
	void invalidDateTabDoesNotDonateItsTimeToTheNextWeekday() {
		var result = BusinessHoursParser.parse("""
				# 영업정보
				월(13/42)
				09:30 ~ 18:30
				화(09/15)
				10:30 ~ 17:30
				""", citation());
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).status()).isEqualTo(HoursStatus.NOT_STATED);
		assertThat(hours.days().get(Day.TUE.ordinal()).openIntervals())
			.containsExactly(new ResearchFact.Interval("10:30", "17:30", false));
	}

	@Test
	void parsesNaturalDaySentencesWithoutAnHoursHeading() {
		var result = BusinessHoursParser.parse("""
				카페 소개 문장이다.
				월요일은 09:00-18:00 운영합니다.
				화요일에는 10:00부터 17:00까지 영업해요.
				일요일에는 휴무입니다.
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).status()).isEqualTo(HoursStatus.OPEN);
		assertThat(hours.days().get(Day.TUE.ordinal()).status()).isEqualTo(HoursStatus.OPEN);
		assertThat(hours.days().get(Day.SUN.ordinal()).status()).isEqualTo(HoursStatus.CLOSED);
		assertThat(hours.days().get(Day.WED.ordinal()).status())
			.isEqualTo(HoursStatus.NOT_STATED);
	}

	@Test
	void parsesOpenerScopedWeekAndClosedDay() {
		var result = BusinessHoursParser.parse("""
				# 카페 온
				서울 마포구 길 12
				# 영업시간
				월-금 09:00-18:00
				토 10:00-16:00
				일 휴무
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).status()).isEqualTo(HoursStatus.OPEN);
		assertThat(hours.days().get(Day.SUN.ordinal()).status()).isEqualTo(HoursStatus.CLOSED);
	}

	@Test
	void canonicalizesAdjacentFullDayAsTwentyFourHours() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				매일 00:00-12:00, 12:00-24:00
				""", citation());

		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days()).allMatch(day -> day.status() == HoursStatus.OPEN_24_HOURS);
	}

	@Test
	void preservesNonconflictingDayWhenAnotherDayConflicts() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 24시간
				월 09:00-18:00
				화 10:00-17:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.CONFLICTED);
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).status())
			.isEqualTo(HoursStatus.NOT_STATED);
		assertThat(hours.days().get(Day.TUE.ordinal()).status()).isEqualTo(HoursStatus.OPEN);
	}

	@Test
	void rejectsBreakOutsideOpenLocallyWhilePreservingValidDay() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 09:00-18:00
				브레이크타임 19:00-20:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(result.validSubsetOnly()).isTrue();
	}

	@Test
	void dropsOutsideBreakBeforeApplyingTheThreeIntervalCap() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 09:00-18:00
				브레이크타임 10:00-10:30, 11:00-11:30, 12:00-12:30, 19:00-20:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(result.validSubsetOnly()).isTrue();
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).breakIntervals()).hasSize(3);
	}

	@Test
	void keepsSameDayAndAfterMidnightBreaksInsideAnOvernightOpenInterval() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 22:00-02:00
				브레이크타임 23:00-24:00, 00:30-01:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(result.validSubsetOnly()).isFalse();
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).breakIntervals()).hasSize(2);
	}

	@Test
	void mergesAdjacentBreaksAcrossMidnightWithinAnOvernightOpenInterval() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 22:00-02:00
				브레이크타임 23:00-24:00, 00:00-01:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).breakIntervals())
			.containsExactly(new ResearchFact.Interval("23:00", "01:00", true));
	}

	@Test
	void unionsCompatibleSameDayAndOvernightOpenTracks() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 22:00-02:00
				월 23:00-24:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).openIntervals()).singleElement()
			.isEqualTo(new ResearchFact.Interval("22:00", "02:00", true));
	}

	@Test
	void dropsAnOtherwiseCompatibleUnionThatCannotFitTheCanonicalIntervalShape() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 00:00-24:00
				월 22:00-02:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.NOT_FOUND);
		assertThat(result.failure()).isEqualTo(BusinessHoursParser.Failure.NONE);
		assertThat(result.fact()).isNull();
	}

	@Test
	void distinguishesFullDayBreakAndLiteralConflictAndNoSurvivorMalformedInput() {
		var fullDayWithBreak = BusinessHoursParser.parse("""
				# 영업시간
				월 00:00-24:00
				브레이크타임 12:00-13:00
				""", citation());
		var literalConflict = BusinessHoursParser.parse("""
				# 영업시간
				월 24시간
				월 00:00-24:00
				브레이크타임 12:00-13:00
				""", citation());
		var malformed = BusinessHoursParser.parse("""
				# 영업시간
				브레이크타임 12:00-13:00
				""", citation());

		assertThat(fullDayWithBreak.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(((BusinessHours) fullDayWithBreak.fact().value()).days()
				.get(Day.MON.ordinal()).status()).isEqualTo(HoursStatus.OPEN);
		assertThat(literalConflict.status()).isEqualTo(BusinessHoursParser.Status.CONFLICTED);
		assertThat(literalConflict.fact()).isNull();
		assertThat(malformed.status()).isEqualTo(BusinessHoursParser.Status.NOT_FOUND);
		assertThat(malformed.failure()).isEqualTo(BusinessHoursParser.Failure.NONE);
	}

	@Test
	void keepsEightCompatibleExceptionEntriesAndDropsTheNinth() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				공휴일 2026-01-01 휴무
				공휴일 2026-01-02 휴무
				공휴일 2026-01-03 휴무
				공휴일 2026-01-04 휴무
				공휴일 2026-01-05 휴무
				공휴일 2026-01-06 휴무
				공휴일 2026-01-07 휴무
				공휴일 2026-01-08 휴무
				공휴일 2026-01-09 휴무
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(result.validSubsetOnly()).isTrue();
		assertThat(((BusinessHours) result.fact().value()).exceptions()).hasSize(8);
	}

	@Test
	void ignoresOversizeLinesOutsideTheOpenedScheduleBlock() {
		var result = BusinessHoursParser.parse(
				"x".repeat(1_025) + "\n# 영업시간\n월 09:00-18:00", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(result.validSubsetOnly()).isFalse();
	}

	@Test
	void scansAtMostTheFirstSixtyFourLogicalLinesInsideAHeadingBlock() {
		String oversizeScheduleLine = "월 " + "x".repeat(1_025) + "\n";
		var result = BusinessHoursParser.parse(
				"# 영업시간\n" + oversizeScheduleLine.repeat(64) + "월 09:00-18:00",
				citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.NOT_FOUND);
		assertThat(result.failure()).isEqualTo(BusinessHoursParser.Failure.NONE);
		assertThat(result.fact()).isNull();
	}

	@Test
	void acceptsDaySetWithItsValueOnTheImmediatelyFollowingLine() {
		var result = BusinessHoursParser.parse("""
				영업시간:
				평일
				09:00-18:00
				""", citation());

		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().subList(0, 5))
			.allMatch(day -> day.status() == HoursStatus.OPEN);
	}

	@Test
	void expandsMultipleNthWeekdayOrdinalsWithCanonicalLabels() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				매월 첫째·셋째 월요일 휴무
				""", citation());

		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.exceptions()).extracting(ResearchFact.ExceptionHours::label)
			.containsExactly("매월 첫째 월요일", "매월 셋째 월요일");
	}

	@Test
	void dropsUnsupportedCompatibleIntervalCardinalityWithoutInventingHours() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 01:00-02:00, 03:00-04:00, 05:00-06:00, 07:00-08:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.NOT_FOUND);
		assertThat(result.failure()).isEqualTo(BusinessHoursParser.Failure.NONE);
		assertThat(result.fact()).isNull();
	}

	@Test
	void canonicalizesDateScopedPublicHolidayLabel() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				공휴일 2026-09-02 휴무
				""", citation());

		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.exceptions()).singleElement()
			.extracting(ResearchFact.ExceptionHours::label)
			.isEqualTo("공휴일 2026-09-02");
	}

	@Test
	void canonicalizesMonthDayAndSameFormRanges() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				공휴일 09월 02일 휴무
				추석 9월 15일 - 9월 17일 휴무
				""", citation());

		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.exceptions()).extracting(ResearchFact.ExceptionHours::label)
			.containsExactly("공휴일 9월 2일", "추석 9월 15일~9월 17일");
	}

	@Test
	void rejectsInvalidReversedAndMixedFormDateSuffixesLocally() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 09:00-18:00
				공휴일 2026-02-30 휴무
				설날 12월 31일~1월 1일 휴무
				추석 2026-09-01~9월 2일 휴무
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(result.validSubsetOnly()).isTrue();
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.exceptions()).isEmpty();
	}

	@Test
	void doesNotCarryDaysetAcrossAnInterveningExceptionForBreakAttribution() {
		var result = BusinessHoursParser.parse("""
				# 영업시간
				월 09:00-18:00
				공휴일 휴무
				브레이크타임 12:00-13:00
				""", citation());

		assertThat(result.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(result.validSubsetOnly()).isTrue();
		BusinessHours hours = (BusinessHours) result.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).breakIntervals()).isEmpty();
		assertThat(hours.exceptions()).singleElement()
			.extracting(ResearchFact.ExceptionHours::label).isEqualTo("공휴일");
	}

	@Test
	void doesNotCarryPendingDaysetAcrossBreakOrIneligibleNonblankLine() {
		var interveningBreak = BusinessHoursParser.parse("""
				# 영업시간
				월
				브레이크타임 12:00-13:00
				09:00-18:00
				""", citation());
		var interveningOversize = BusinessHoursParser.parse(
				"# 영업시간\n월\n" + "x".repeat(1_025) + "\n09:00-18:00", citation());

		assertThat(interveningBreak.status()).isEqualTo(BusinessHoursParser.Status.NOT_FOUND);
		assertThat(interveningBreak.failure()).isEqualTo(BusinessHoursParser.Failure.NONE);
		assertThat(interveningOversize.status()).isEqualTo(BusinessHoursParser.Status.NOT_FOUND);
		assertThat(interveningOversize.failure()).isEqualTo(BusinessHoursParser.Failure.NONE);
	}

	@Test
	void rejectsExceptionPrefixesWithoutAnExactTokenBoundary() {
		var exception = BusinessHoursParser.parse("""
				# 영업시간
				공휴일휴무
				""", citation());
		var breakPrefix = BusinessHoursParser.parse("""
				# 영업시간
				월 09:00-18:00
				브레이크타임12:00-13:00
				""", citation());

		assertThat(exception.status()).isEqualTo(BusinessHoursParser.Status.NOT_FOUND);
		assertThat(exception.failure()).isEqualTo(BusinessHoursParser.Failure.NONE);
		assertThat(breakPrefix.status()).isEqualTo(BusinessHoursParser.Status.AVAILABLE);
		assertThat(breakPrefix.validSubsetOnly()).isTrue();
		BusinessHours hours = (BusinessHours) breakPrefix.fact().value();
		assertThat(hours.days().get(Day.MON.ordinal()).breakIntervals()).isEmpty();
	}

	private static Citation citation() {
		return new Citation(SourceKind.KAKAO_MAP_PLACE_PAGE,
				RetrievalMethod.TAVILY_EXTRACT, "https://place.map.kakao.com/12345",
				null, null, Instant.parse("2026-09-02T01:02:03Z"));
	}
}
