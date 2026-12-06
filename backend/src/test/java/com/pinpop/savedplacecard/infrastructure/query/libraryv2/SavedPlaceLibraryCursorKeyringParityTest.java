package com.pinpop.savedplacecard.infrastructure.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import com.pinpop.savedplacecard.infrastructure.query.SavedPlaceCardCursorKeyring;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryCursorKeyringParityTest {

	private static final String KEY = Base64.getUrlEncoder().withoutPadding()
			.encodeToString(new byte[32]);

	@Test
	void acceptsTheSameValidGrammarAsTheExistingQueryKeyring() {
		for (Case sample : new Case[] {
				new Case("k1=" + KEY, "k1"),
				new Case("old=" + KEY + ",active=" + KEY, "active"),
				new Case("a=" + KEY + ",b=" + KEY + ",c=" + KEY + ",d=" + KEY, "c") }) {
			assertThatCode(() -> SavedPlaceCardCursorKeyring.parse(
					sample.entries(), sample.activeKid())).doesNotThrowAnyException();
			assertThatCode(() -> SavedPlaceLibraryCursorKeyring.parse(
					sample.entries(), sample.activeKid())).doesNotThrowAnyException();
		}
	}

	@Test
	void rejectsTheSameHostileGrammarAsTheExistingQueryKeyring() {
		for (Case sample : new Case[] {
				new Case(null, "k1"), new Case("k1=" + KEY, null),
				new Case("", "k1"), new Case("k1", "k1"),
				new Case("k1==" + KEY, "k1"), new Case("k1=" + KEY + ",", "k1"),
				new Case("k1=" + KEY + ",k1=" + KEY, "k1"),
				new Case("missing=" + KEY, "k1"), new Case("bad kid=" + KEY, "bad kid"),
				new Case("k1=" + KEY + "=", "k1"),
				new Case("a=" + KEY + ",b=" + KEY + ",c=" + KEY + ",d=" + KEY
						+ ",e=" + KEY, "a") }) {
			assertThatThrownBy(() -> SavedPlaceCardCursorKeyring.parse(
					sample.entries(), sample.activeKid()))
					.as("existing: " + sample).isInstanceOf(IllegalArgumentException.class);
			assertThatThrownBy(() -> SavedPlaceLibraryCursorKeyring.parse(
					sample.entries(), sample.activeKid()))
					.as("library: " + sample).isInstanceOf(IllegalArgumentException.class);
		}
	}

	private record Case(String entries, String activeKid) {
	}
}
