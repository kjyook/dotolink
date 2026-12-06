package com.pinpop.extraction.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class EvidenceOffsetsTest {

	@Test
	void codePointLengthCountsAstralCharactersOnce() {
		assertThat(EvidenceOffsets.codePointLength("🍰🍰abc")).isEqualTo(5);
		assertThat("🍰🍰abc".length()).isEqualTo(7);
	}

	@Test
	void sliceUsesCodePointsNotUtf16Units() {
		assertThat(EvidenceOffsets.codePointSlice("🍰🍰abc", 2, 5)).isEqualTo("abc");
		assertThat(EvidenceOffsets.codePointSlice("🍰🍰abc", 0, 1)).isEqualTo("🍰");
		assertThat(EvidenceOffsets.codePointSlice("한글과 emoji 💛 끝", 0, 3)).isEqualTo("한글과");
	}

	@Test
	void sliceRejectsOutOfRangeSpans() {
		assertThatIllegalArgumentException().isThrownBy(() -> EvidenceOffsets.codePointSlice("abc", -1, 2));
		assertThatIllegalArgumentException().isThrownBy(() -> EvidenceOffsets.codePointSlice("abc", 2, 1));
		assertThatIllegalArgumentException().isThrownBy(() -> EvidenceOffsets.codePointSlice("abc", 0, 4));
	}

	@Test
	void lowestOccurrenceWinsForRepeatedQuotes() {
		String caption = "🍰 카페 무브먼트 좋아요. 다시 가고 싶은 카페 무브먼트!";
		assertThat(EvidenceOffsets.lowestOccurrenceStart(caption, "카페 무브먼트")).hasValue(2);
		assertThat(EvidenceOffsets.lowestOccurrenceStart(caption, "없는 문장")).isEmpty();
		assertThat(EvidenceOffsets.lowestOccurrenceStart(caption, "")).isEmpty();
	}

	@Test
	void utf8ByteLengthMatchesEncoding() {
		assertThat(EvidenceOffsets.utf8ByteLength("a")).isEqualTo(1);
		assertThat(EvidenceOffsets.utf8ByteLength("ü")).isEqualTo(2);
		assertThat(EvidenceOffsets.utf8ByteLength("가")).isEqualTo(3);
		assertThat(EvidenceOffsets.utf8ByteLength("🍕")).isEqualTo(4);
	}
}
