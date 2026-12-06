package com.pinpop.placeresolution.domain.context;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SourceCaptionOwnershipV1Test {

	private final SourceCaptionOwnershipV1 policy = new SourceCaptionOwnershipV1();

	@Test
	void assignedNamesKeepCodePointOrderAndRejectReuseReverseOverlapAndWrongSlices() {
		String caption = "😀 A카페 A카페";
		var first = place("A카페", 2, 5);
		var second = place("A카페", 6, 9);
		assertThatCode(() -> this.policy.validate(caption, context(List.of(first, second))))
				.doesNotThrowAnyException();
		for (var places : List.of(List.of(first, first), List.of(second, first),
				List.of(place("A카페", 1, 4)))) {
			assertThatThrownBy(() -> this.policy.validate(caption, context(places)))
					.isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> this.policy.validate("서울카페", context(List.of(
				place("서울카페", 0, 4), place("카페", 2, 4)))))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = { "2 곳", "2\t곳", "2\n곳" })
	void preservesTheExistingAsciiWhitespaceCountGrammar(String token) {
		String caption = token + "\nA카페\nB카페";
		var count = new SourceCaptionOwnershipV1.Count(2, new SourceCaptionOwnershipV1.Range(0, token.length()));
		var base = context(List.of(place("A카페", token.length() + 1, token.length() + 4),
				place("B카페", token.length() + 5, token.length() + 8)));
		var collection = new SourceCaptionOwnershipV1.Collection(absent(), count, count.evidenceRef());
		assertThatCode(() -> this.policy.validate(caption, new SourceCaptionOwnershipV1.CaptionContext(
				collection, base.sourcePresentation(), List.of(), base.placeContexts(), base.rawPlaceItemCount(), base.namedPlaceCount(), 0)))
				.doesNotThrowAnyException();
	}

	@ParameterizedTest
	@ValueSource(strings = { "2\u00a0곳", "08곳", "2곳 3곳", "두 곳" })
	void doesNotBroadenTheExistingDeclaredCountParser(String token) {
		var base = context(List.of(place("A카페", token.length() + 1, token.length() + 4)));
		var count = new SourceCaptionOwnershipV1.Count(2, new SourceCaptionOwnershipV1.Range(0, token.length()));
		var collection = new SourceCaptionOwnershipV1.Collection(absent(), count, count.evidenceRef());
		assertThatThrownBy(() -> this.policy.validate(token + "\nA카페", new SourceCaptionOwnershipV1.CaptionContext(
				collection, base.sourcePresentation(), List.of(), base.placeContexts(), base.rawPlaceItemCount(), base.namedPlaceCount(), 0)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void retainsContractWhitespaceAndContextBearingBusinessHoursPolicy() {
		String caption = "\u00a0성수\ufeff\nA카페\n영업 12:00 - 20:00";
		var base = context(List.of(place("A카페", 5, 8)));
		var collection = new SourceCaptionOwnershipV1.Collection(
				new SourceCaptionOwnershipV1.Field("성수", new SourceCaptionOwnershipV1.Range(1, 3)),
				new SourceCaptionOwnershipV1.Count(null, null), null);
		var hours = new SourceCaptionOwnershipV1.TextEvidence("12:00 - 20:00", new SourceCaptionOwnershipV1.Range(9, 25));
		var place = new SourceCaptionOwnershipV1.Place(base.placeContexts().getFirst().identityContext(),
				new SourceCaptionOwnershipV1.Details(null, List.of(), List.of(), List.of(hours)));
		var value = new SourceCaptionOwnershipV1.CaptionContext(collection, base.sourcePresentation(), List.of(), List.of(place), 1, 1, 0);
		assertThatCode(() -> this.policy.validate(caption, value)).doesNotThrowAnyException();
		assertThatThrownBy(() -> this.policy.validate(caption.replace("영업", "행사"), value))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void sourceStructureAndPersistedCountsJointlyControlTheSingleGate() {
		String caption = "고소한 파이가 있어요.\n📍 달빛집\n메뉴\n1. 파이\n2. 쿠키\n서울 마포구 동교로 18";
		int start = caption.codePointCount(0, caption.indexOf("달빛집"));
		var names = List.of(new SourceCaptionOwnershipV1.Range(start, start + 3));
		for (int[] counts : List.of(new int[] {1, 1, 0}, new int[] {2, 2, 1})) {
			var layout = SourceCaptionOwnershipV1.layout(caption, names, counts[0], counts[1], counts[2]);
			org.assertj.core.api.Assertions.assertThat(layout.entries()).hasSize(1);
			org.assertj.core.api.Assertions.assertThat(layout.single()).isTrue();
			org.assertj.core.api.Assertions.assertThat(layout.descriptionWindow(0).start()).isZero();
		}
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.layout(caption, names, 2, 1, 0).single()).isFalse();
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.layout(caption + "\n📍 다른집", names, 1, 1, 0).single()).isFalse();
	}

	@Test
	void exactCopiedProofPrecedesCanonicalEarliestValueSelection() {
		String caption = "👨‍👩‍👧‍👦 가\n📍 달빛집\n성수역 성수역";
		int start = caption.codePointCount(0, caption.indexOf("성수역"));
		var owner = new SourceCaptionOwnershipV1.Bounds(start, caption.codePointCount(0, caption.length()));
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.copiedWithin(caption, "성수역", "역 성수역", owner))
				.isEqualTo(new SourceCaptionOwnershipV1.Range(start, start + 3));
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.copiedWithin(caption, "성수역", "없는 성수역", owner)).isNull();
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.copiedWithin(caption, "성수역", "달빛집", owner)).isNull();
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.copiedCandidates(caption, "가", "가")).isEmpty();
	}

	@Test
	void omittedRowsNestedAddressPinsAndNonconsecutiveNumbersDoNotCreateFalseSingle() {
		String caption = "❶ 달빛집\n📍 서울 마포구 동교로 18\n❷ 다른집\n📍 서울 성동구 연무장길 22";
		var one = List.of(new SourceCaptionOwnershipV1.Range(2, 5));
		var layout = SourceCaptionOwnershipV1.layout(caption, one, 1, 1, 0);
		org.assertj.core.api.Assertions.assertThat(layout.entries()).hasSize(2);
		org.assertj.core.api.Assertions.assertThat(layout.single()).isFalse();
		String notContinuous = "3. 달빛집\n서울 마포구 동교로 18";
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.layout(notContinuous,
				List.of(new SourceCaptionOwnershipV1.Range(3, 6)), 1, 1, 0).single()).isFalse();
	}

	@Test
	void oneKnownEntryCannotPromoteAnUncertainNumberedLocationListToSingle() {
		String caption = "고소한 파이가 있어요.\n📍 달빛집\n3. 푸른집\n합정역\n4. 해집\n성수역";
		int start = caption.codePointCount(0, caption.indexOf("달빛집"));
		var layout = SourceCaptionOwnershipV1.layout(caption, List.of(new SourceCaptionOwnershipV1.Range(start, start + 3)), 1, 1, 0);
		org.assertj.core.api.Assertions.assertThat(layout.entries()).hasSize(1);
		org.assertj.core.api.Assertions.assertThat(layout.single()).isFalse();
		org.assertj.core.api.Assertions.assertThat(layout.descriptionWindow(0).end()).isEqualTo(caption.codePointCount(0, caption.indexOf("3.")));
	}

	@Test
	void sameEntryRequiresEarliestNameButDifferentEntriesRetainTheirOwnAssignments() {
		String caption = "📍 달빛집\n서울 마포구 동교로 18\n달빛집 메뉴";
		assertThatCode(() -> policy.validate(caption, context(List.of(place("달빛집", 2, 5))))).doesNotThrowAnyException();
		int later = caption.codePointCount(0, caption.lastIndexOf("달빛집"));
		assertThatThrownBy(() -> policy.validate(caption, context(List.of(place("달빛집", later, later + 3)))))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void lineEndingDetectionRetainsOriginalCodePointCoordinatesAndLotAddresses() {
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.isAddressText("서울 중구 남산동1가 2")).isTrue();
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.isAddressText("피자가 담백할 정도로 고소해요.")).isFalse();
		org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.isAddressText("다시 피자가 2개 나와요.")).isFalse();
		String caption = "😀 고소한 파이가 있어요.\r\n📍 달빛집\r\n서울 중구 남산동1가 2";
		int start = caption.codePointCount(0, caption.indexOf("달빛집"));
		var names = List.of(new SourceCaptionOwnershipV1.Range(start, start + 3));
		var layout = SourceCaptionOwnershipV1.layout(caption, names, 1, 1, 0);
		org.assertj.core.api.Assertions.assertThat(layout.single()).isTrue();
		org.assertj.core.api.Assertions.assertThat(layout.entries().getFirst().start()).isEqualTo(start - 2);
		org.assertj.core.api.Assertions.assertThat(layout.descriptionWindow(0).end()).isEqualTo(caption.codePointCount(0, caption.length()));
	}

	@Test
	void numericAddressTokensRequireACompleteNumber() {
		for (String prose : List.of("성수동 1등 파이가게", "성수동 12개 파이", "서울 동교로 18가지 메뉴", "서울 동교로 18.5가지 메뉴"))
			org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.isAddressText(prose)).as(prose).isFalse();
		for (String address : List.of("성수동 2", "성수동 2-1", "서울 동교로 18-1 2층", "서울 동교로 18.", "서울 중구 남산동1가 2-1。"))
			org.assertj.core.api.Assertions.assertThat(SourceCaptionOwnershipV1.isAddressText(address)).as(address).isTrue();
	}

	@Test
	void nestedStationPinRemainsASeparateHeaderWhenItNamesAnotherGroundedPlace() {
		String caption = "1. 달빛집\n📍 합정역\n파이가 고소해요.";
		var layout = SourceCaptionOwnershipV1.layout(caption, List.of(
				new SourceCaptionOwnershipV1.Range(3, 6), new SourceCaptionOwnershipV1.Range(9, 12)), 2, 2, 0);
		org.assertj.core.api.Assertions.assertThat(layout.entry(0)).isNull();
		org.assertj.core.api.Assertions.assertThat(layout.entry(1).start()).isEqualTo(7);
		org.assertj.core.api.Assertions.assertThat(layout.descriptionWindow(0).end()).isEqualTo(7);
	}

	private static SourceCaptionOwnershipV1.CaptionContext context(List<SourceCaptionOwnershipV1.Place> places) {
		return new SourceCaptionOwnershipV1.CaptionContext(new SourceCaptionOwnershipV1.Collection(
				absent(), new SourceCaptionOwnershipV1.Count(null, null), null),
				new SourceCaptionOwnershipV1.Presentation(new SourceCaptionOwnershipV1.Title(null, List.of()), List.of()),
				List.of(), places, places.size(), places.size(), 0);
	}

	private static SourceCaptionOwnershipV1.Place place(String name, int start, int end) {
		return new SourceCaptionOwnershipV1.Place(new SourceCaptionOwnershipV1.Identity(
				new SourceCaptionOwnershipV1.Field(name, new SourceCaptionOwnershipV1.Range(start, end)),
				absent(), absent(), absent(), absent()),
				new SourceCaptionOwnershipV1.Details(null, List.of(), List.of(), List.of()));
	}

	private static SourceCaptionOwnershipV1.Field absent() {
		return new SourceCaptionOwnershipV1.Field(null, null);
	}
}
