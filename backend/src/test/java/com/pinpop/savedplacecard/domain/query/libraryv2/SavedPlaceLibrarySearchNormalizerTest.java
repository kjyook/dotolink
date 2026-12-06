package com.pinpop.savedplacecard.domain.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

class SavedPlaceLibrarySearchNormalizerTest {

	private static final int[] WHITESPACE = IntStream.concat(
			IntStream.concat(IntStream.rangeClosed(0x0009, 0x000D),
					IntStream.rangeClosed(0x001C, 0x0020)),
			IntStream.of(0x0085, 0x00A0, 0x1680, 0x2000, 0x2001, 0x2002,
					0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009,
					0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF))
			.toArray();

	@Test
	void appliesNfkcAsciiOnlyFoldAndExactWhitespaceCollapse() {
		assertThat(SavedPlaceLibrarySearchNormalizer.normalize("ＡＢＣ　카페"))
				.isEqualTo("abc 카페");
		assertThat(SavedPlaceLibrarySearchNormalizer.normalize("Straße"))
				.isEqualTo("straße");
		assertThat(SavedPlaceLibrarySearchNormalizer.normalize("ÄBC"))
				.isEqualTo("Äbc");
		assertThat(SavedPlaceLibrarySearchNormalizer.normalize("가"))
				.isEqualTo("가");
		assertThat(SavedPlaceLibrarySearchNormalizer.normalize("가"))
				.isEqualTo("가");
		for (int codePoint : WHITESPACE) {
			String input = "  A" + new String(Character.toChars(codePoint)) + "\tB  ";
			assertThat(SavedPlaceLibrarySearchNormalizer.normalize(input))
					.as("U+%04X", codePoint)
					.isEqualTo("a b");
		}
		assertThat(SavedPlaceLibrarySearchNormalizer.normalize("a\u200Bb"))
				.isEqualTo("a\u200Bb");
	}

	@Test
	void validatesScalarAndUtf8QueryBoundsAfterNormalization() {
		assertThat(SavedPlaceLibrarySearchNormalizer.query("  카 페  ").normalized())
				.isEqualTo("카 페");
		assertThat(SavedPlaceLibrarySearchNormalizer.query("ab").normalized())
				.isEqualTo("ab");
		assertThat(SavedPlaceLibrarySearchNormalizer.query("😀😀").normalized())
				.isEqualTo("😀😀");

		assertThatThrownBy(() -> SavedPlaceLibrarySearchNormalizer.query("a"))
				.isInstanceOf(SavedPlaceLibrarySearchNormalizer.InvalidQueryException.class);
		assertThatThrownBy(() -> SavedPlaceLibrarySearchNormalizer.query("a".repeat(65)))
				.isInstanceOf(SavedPlaceLibrarySearchNormalizer.InvalidQueryException.class);
		assertThat(SavedPlaceLibrarySearchNormalizer.query("😀".repeat(64)).normalized())
				.hasSize(128);
		assertThatThrownBy(() -> SavedPlaceLibrarySearchNormalizer.query("😀".repeat(65)))
				.isInstanceOf(SavedPlaceLibrarySearchNormalizer.InvalidQueryException.class);
		assertThatThrownBy(() -> SavedPlaceLibrarySearchNormalizer.query("ab\0cd"))
				.isInstanceOf(SavedPlaceLibrarySearchNormalizer.InvalidQueryException.class);
		assertThatThrownBy(() -> SavedPlaceLibrarySearchNormalizer.normalize("x\uD800y"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> SavedPlaceLibrarySearchNormalizer.normalize("x\uDC00y"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void escapesPercentUnderscoreAndBackslashAsLiteralLikeData() {
		var value = SavedPlaceLibrarySearchNormalizer.query("A%_\\B");

		assertThat(value.normalized()).isEqualTo("a%_\\b");
		assertThat(value.escapedLikeLiteral()).isEqualTo("a\\%\\_\\\\b");
		assertThat(SavedPlaceLibrarySearchNormalizer.contains(
				SavedPlaceLibrarySearchNormalizer.query("%_"), "앞 %_ 뒤"))
				.isTrue();
		assertThat(SavedPlaceLibrarySearchNormalizer.contains(
				SavedPlaceLibrarySearchNormalizer.query("%_"), "앞 xx 뒤"))
				.isFalse();
	}
}
