package com.pinpop.extraction.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class CaptionTest {

	@Test
	void absentOrTrimEmptyTextIsOmitted() {
		for (String raw : new String[] {null, "", "   ", "\n\t  　", "\u00a0", "\u202f", "\ufeff"}) {
			Caption caption = Caption.fromRawText(raw);
			assertThat(caption.status()).isEqualTo(CaptionStatus.OMITTED);
			assertThat(caption.text()).isNull();
			assertThat(caption.omittedReason()).isEqualTo(ChannelOmittedReason.CAPTION_NOT_FOUND);
			assertThat(caption.byteLength()).isZero();
		}
	}

	@Test
	void boundedTextIsCollectedVerbatimIncludingSurroundingWhitespace() {
		String raw = "  성수 카페 ☕ 기록  ";
		Caption caption = Caption.fromRawText(raw);
		assertThat(caption.status()).isEqualTo(CaptionStatus.COLLECTED);
		assertThat(caption.text()).isEqualTo(raw);
		assertThat(caption.byteLength()).isEqualTo(EvidenceOffsets.utf8ByteLength(raw));
	}

	@Test
	void exactlySixteenKiBStaysCollected() {
		String raw = "가".repeat(5461) + "a";
		assertThat(EvidenceOffsets.utf8ByteLength(raw)).isEqualTo(PreviewContract.CAPTION_MAX_BYTES);
		Caption caption = Caption.fromRawText(raw);
		assertThat(caption.status()).isEqualTo(CaptionStatus.COLLECTED);
		assertThat(caption.byteLength()).isEqualTo(PreviewContract.CAPTION_MAX_BYTES);
	}

	@Test
	void oversizedTextTruncatesOnACodePointBoundary() {
		String pizza = "🍕";
		String raw = "a".repeat(PreviewContract.CAPTION_MAX_BYTES - 2) + pizza + "tail";
		Caption caption = Caption.fromRawText(raw);
		assertThat(caption.status()).isEqualTo(CaptionStatus.TRUNCATED);
		assertThat(caption.text()).isEqualTo("a".repeat(PreviewContract.CAPTION_MAX_BYTES - 2));
		assertThat(caption.byteLength()).isEqualTo(PreviewContract.CAPTION_MAX_BYTES - 2);
	}

	@Test
	void oversizedTextEndingExactlyAtTheCapKeepsTheFullBudget() {
		String raw = "가".repeat(5461) + "a" + "이후는 잘립니다";
		Caption caption = Caption.fromRawText(raw);
		assertThat(caption.status()).isEqualTo(CaptionStatus.TRUNCATED);
		assertThat(caption.byteLength()).isEqualTo(PreviewContract.CAPTION_MAX_BYTES);
		assertThat(caption.text()).isEqualTo("가".repeat(5461) + "a");
	}

	@Test
	void invariantsRejectInconsistentStates() {
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Caption("text", CaptionStatus.OMITTED, ChannelOmittedReason.CAPTION_NOT_FOUND, 0));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Caption(null, CaptionStatus.OMITTED, ChannelOmittedReason.NOT_REQUESTED_BY_SCOPE, 0));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Caption(null, CaptionStatus.OMITTED, ChannelOmittedReason.CAPTION_NOT_FOUND, 1));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Caption("본문", CaptionStatus.COLLECTED, null, 5));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Caption("   ", CaptionStatus.COLLECTED, null, 3));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Caption("\u00a0", CaptionStatus.COLLECTED, null, 2));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Caption("본문", CaptionStatus.COLLECTED, ChannelOmittedReason.CAPTION_NOT_FOUND, 6));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Caption("\ud83c", CaptionStatus.COLLECTED, null, 1));
	}
}
