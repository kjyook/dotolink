package com.pinpop.placeresolution.application.service.proof;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Exact, dependency-free JSON projection for the authenticated proof plaintext. */
final class CanonicalPlaceSaveProofJson {

	private CanonicalPlaceSaveProofJson() {
	}

	static byte[] serialize(PlaceSaveProofClaims claims) throws PayloadTooLargeException {
		Writer writer = new Writer();
		writer.raw("{");
		writer.name("v");
		writer.number(claims.v());
		writer.commaName("purpose");
		writer.string(claims.purpose());
		writer.commaName("resolutionSchemaVersion");
		writer.string(claims.resolutionSchemaVersion());
		writer.commaName("requestId");
		writer.string(claims.requestId());
		writer.commaName("issuedAt");
		writer.number(claims.issuedAt());
		writer.commaName("expiresAt");
		writer.number(claims.expiresAt());
		writer.commaName("providerSnapshotObservedAt");
		writer.number(claims.providerSnapshotObservedAt());
		writer.commaName("snapshotRevision");
		writer.number(claims.snapshotRevision());
		writer.commaName("source");
		writeSource(writer, claims.source());
		writer.commaName("candidates");
		writer.raw("[");
		for (int index = 0; index < claims.candidates().size(); index++) {
			if (index > 0) {
				writer.raw(",");
			}
			writeCandidate(writer, claims.candidates().get(index));
		}
		writer.raw("]}");
		return writer.finish();
	}

	private static void writeSource(Writer writer, PlaceSaveProofClaims.Source source) {
		writer.raw("{");
		writer.name("normalizedUrl");
		writer.string(source.normalizedUrl());
		writer.commaName("platform");
		writer.string(source.platform());
		writer.commaName("resolvedContentType");
		writer.string(source.resolvedContentType());
		writer.commaName("previewObservation");
		if (source.previewObservation() == null) {
			writer.raw("null");
		}
		else {
			PlaceSaveProofClaims.PreviewObservation preview = source.previewObservation();
			writer.raw("{");
			writer.name("url");
			writer.string(preview.url());
			writer.commaName("observedAt");
			writer.number(preview.observedAt());
			writer.commaName("retentionClass");
			writer.string(preview.retentionClass());
			writer.raw("}");
		}
		writer.raw("}");
	}

	private static void writeCandidate(Writer writer, PlaceSaveProofClaims.Candidate candidate) {
		writer.raw("{");
		writer.name("placeContextId");
		writer.string(candidate.placeContextId());
		writer.commaName("captionPlaceName");
		writer.string(candidate.captionPlaceName());
		writer.commaName("candidateId");
		writer.string(candidate.candidateId());
		writer.commaName("provider");
		writer.string(candidate.provider());
		writer.commaName("providerPlaceId");
		writer.string(candidate.providerPlaceId());
		writer.commaName("placeName");
		writer.string(candidate.placeName());
		writer.commaName("categoryName");
		writer.nullableString(candidate.categoryName());
		writer.commaName("categoryGroupCode");
		writer.nullableString(candidate.categoryGroupCode());
		writer.commaName("categoryGroupName");
		writer.nullableString(candidate.categoryGroupName());
		writer.commaName("phone");
		writer.nullableString(candidate.phone());
		writer.commaName("addressName");
		writer.nullableString(candidate.addressName());
		writer.commaName("roadAddressName");
		writer.nullableString(candidate.roadAddressName());
		writer.commaName("longitude");
		writer.string(PlaceSaveProofContract.canonicalCoordinate(candidate.longitude()));
		writer.commaName("latitude");
		writer.string(PlaceSaveProofContract.canonicalCoordinate(candidate.latitude()));
		writer.commaName("placeUrl");
		writer.string(candidate.placeUrl());
		writer.commaName("providerRank");
		writer.number(candidate.providerRank());
		writer.commaName("regionMatch");
		writer.string(candidate.regionMatch());
		writer.raw("}");
	}

	static PlaceSaveProofClaims parse(byte[] plaintext) throws InvalidPayloadException {
		if (plaintext.length > PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) {
			throw new InvalidPayloadException();
		}
		try {
			String json = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(plaintext)).toString();
			Reader reader = new Reader(json);
			reader.expect('{');
			reader.name("v");
			int version = reader.readInt();
			reader.commaName("purpose");
			String purpose = reader.readString();
			reader.commaName("resolutionSchemaVersion");
			String schemaVersion = reader.readString();
			reader.commaName("requestId");
			String requestId = reader.readString();
			reader.commaName("issuedAt");
			long issuedAt = reader.readLong();
			reader.commaName("expiresAt");
			long expiresAt = reader.readLong();
			reader.commaName("providerSnapshotObservedAt");
			long observedAt = reader.readLong();
			reader.commaName("snapshotRevision");
			int snapshotRevision = reader.readInt();
			reader.commaName("source");
			PlaceSaveProofClaims.Source source = readSource(reader);
			reader.commaName("candidates");
			List<PlaceSaveProofClaims.Candidate> candidates = readCandidates(reader);
			reader.expect('}');
			reader.requireEnd();
			return new PlaceSaveProofClaims(
					version, purpose, schemaVersion, requestId, issuedAt, expiresAt,
					observedAt, snapshotRevision, source, candidates);
		}
		catch (CharacterCodingException | IllegalArgumentException
				| NullPointerException exception) {
			throw new InvalidPayloadException();
		}
	}

	private static PlaceSaveProofClaims.Source readSource(Reader reader) {
		reader.expect('{');
		reader.name("normalizedUrl");
		String normalizedUrl = reader.readString();
		reader.commaName("platform");
		String platform = reader.readString();
		reader.commaName("resolvedContentType");
		String resolvedContentType = reader.readString();
		reader.commaName("previewObservation");
		PlaceSaveProofClaims.PreviewObservation preview = null;
		if (!reader.readNull()) {
			reader.expect('{');
			reader.name("url");
			String url = reader.readString();
			reader.commaName("observedAt");
			long observedAt = reader.readLong();
			reader.commaName("retentionClass");
			String retentionClass = reader.readString();
			reader.expect('}');
			preview = new PlaceSaveProofClaims.PreviewObservation(
					url, observedAt, retentionClass);
		}
		reader.expect('}');
		return new PlaceSaveProofClaims.Source(
				normalizedUrl, platform, resolvedContentType, preview);
	}

	private static List<PlaceSaveProofClaims.Candidate> readCandidates(Reader reader) {
		reader.expect('[');
		List<PlaceSaveProofClaims.Candidate> candidates = new ArrayList<>();
		if (reader.peek(']')) {
			reader.expect(']');
			return List.of();
		}
		do {
			if (candidates.size() >= PlaceSaveProofContract.MAX_CANDIDATES) {
				throw new IllegalArgumentException();
			}
			candidates.add(readCandidate(reader));
		} while (reader.consume(','));
		reader.expect(']');
		return List.copyOf(candidates);
	}

	private static PlaceSaveProofClaims.Candidate readCandidate(Reader reader) {
		reader.expect('{');
		reader.name("placeContextId");
		String placeContextId = reader.readString();
		reader.commaName("captionPlaceName");
		String captionPlaceName = reader.readString();
		reader.commaName("candidateId");
		String candidateId = reader.readString();
		reader.commaName("provider");
		String provider = reader.readString();
		reader.commaName("providerPlaceId");
		String providerPlaceId = reader.readString();
		reader.commaName("placeName");
		String placeName = reader.readString();
		reader.commaName("categoryName");
		String categoryName = reader.readNullableString();
		reader.commaName("categoryGroupCode");
		String categoryGroupCode = reader.readNullableString();
		reader.commaName("categoryGroupName");
		String categoryGroupName = reader.readNullableString();
		reader.commaName("phone");
		String phone = reader.readNullableString();
		reader.commaName("addressName");
		String addressName = reader.readNullableString();
		reader.commaName("roadAddressName");
		String roadAddressName = reader.readNullableString();
		reader.commaName("longitude");
		BigDecimal longitude = new BigDecimal(reader.readString());
		reader.commaName("latitude");
		BigDecimal latitude = new BigDecimal(reader.readString());
		reader.commaName("placeUrl");
		String placeUrl = reader.readString();
		reader.commaName("providerRank");
		int providerRank = reader.readInt();
		reader.commaName("regionMatch");
		String regionMatch = reader.readString();
		reader.expect('}');
		return new PlaceSaveProofClaims.Candidate(
				placeContextId, captionPlaceName, candidateId, provider, providerPlaceId,
				placeName, categoryName, categoryGroupCode, categoryGroupName, phone,
				addressName, roadAddressName, longitude, latitude, placeUrl, providerRank,
				regionMatch);
	}

	static final class PayloadTooLargeException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		PayloadTooLargeException() {
			super("place save proof payload exceeds its configured bound");
		}
	}

	static final class InvalidPayloadException extends Exception {

		private static final long serialVersionUID = 1L;
	}

	private static final class Writer {

		private static final byte[] HEX = "0123456789ABCDEF".getBytes(StandardCharsets.US_ASCII);

		private final byte[] bytes = new byte[PlaceSaveProofContract.MAX_PLAINTEXT_BYTES];

		private int length;

		void name(String name) {
			raw("\"");
			raw(name);
			raw("\":");
		}

		void commaName(String name) {
			raw(",");
			name(name);
		}

		void nullableString(String value) {
			if (value == null) {
				raw("null");
			}
			else {
				string(value);
			}
		}

		void number(long value) {
			raw(Long.toString(value));
		}

		void string(String value) {
			PlaceSaveProofContract.requireWellFormedUnicode(value);
			writeAscii('"');
			for (int index = 0; index < value.length(); ) {
				int codePoint = value.codePointAt(index);
				index += Character.charCount(codePoint);
				switch (codePoint) {
					case '"' -> raw("\\\"");
					case '\\' -> raw("\\\\");
					case '\b' -> raw("\\b");
					case '\t' -> raw("\\t");
					case '\n' -> raw("\\n");
					case '\f' -> raw("\\f");
					case '\r' -> raw("\\r");
					default -> {
						if (codePoint < 0x20) {
							raw("\\u00");
							writeAscii(HEX[(codePoint >>> 4) & 0x0f]);
							writeAscii(HEX[codePoint & 0x0f]);
						}
						else {
							writeUtf8(codePoint);
						}
					}
				}
			}
			writeAscii('"');
		}

		void raw(String value) {
			for (int index = 0; index < value.length(); index++) {
				char character = value.charAt(index);
				if (character > 0x7f) {
					throw new IllegalArgumentException("canonical JSON literal must be ASCII");
				}
				writeAscii(character);
			}
		}

		private void writeUtf8(int codePoint) {
			if (codePoint <= 0x7f) {
				writeAscii(codePoint);
			}
			else if (codePoint <= 0x7ff) {
				writeAscii(0xc0 | (codePoint >>> 6));
				writeAscii(0x80 | (codePoint & 0x3f));
			}
			else if (codePoint <= 0xffff) {
				writeAscii(0xe0 | (codePoint >>> 12));
				writeAscii(0x80 | ((codePoint >>> 6) & 0x3f));
				writeAscii(0x80 | (codePoint & 0x3f));
			}
			else {
				writeAscii(0xf0 | (codePoint >>> 18));
				writeAscii(0x80 | ((codePoint >>> 12) & 0x3f));
				writeAscii(0x80 | ((codePoint >>> 6) & 0x3f));
				writeAscii(0x80 | (codePoint & 0x3f));
			}
		}

		private void writeAscii(int value) {
			if (this.length >= this.bytes.length) {
				throw new PayloadTooLargeException();
			}
			this.bytes[this.length++] = (byte) value;
		}

		byte[] finish() {
			return Arrays.copyOf(this.bytes, this.length);
		}
	}

	private static final class Reader {

		private final String input;

		private int index;

		Reader(String input) {
			this.input = input;
		}

		void name(String expected) {
			expect('"');
			for (int offset = 0; offset < expected.length(); offset++) {
				expect(expected.charAt(offset));
			}
			expect('"');
			expect(':');
		}

		void commaName(String expected) {
			expect(',');
			name(expected);
		}

		String readNullableString() {
			return readNull() ? null : readString();
		}

		boolean readNull() {
			if (this.input.startsWith("null", this.index)) {
				this.index += 4;
				return true;
			}
			return false;
		}

		String readString() {
			expect('"');
			StringBuilder value = new StringBuilder();
			while (this.index < this.input.length()) {
				char current = this.input.charAt(this.index++);
				if (current == '"') {
					return value.toString();
				}
				if (current < 0x20) {
					throw new IllegalArgumentException();
				}
				if (current == '\\') {
					readEscape(value);
				}
				else if (Character.isHighSurrogate(current)) {
					if (this.index >= this.input.length()
							|| !Character.isLowSurrogate(this.input.charAt(this.index))) {
						throw new IllegalArgumentException();
					}
					value.append(current).append(this.input.charAt(this.index++));
				}
				else if (Character.isLowSurrogate(current)) {
					throw new IllegalArgumentException();
				}
				else {
					value.append(current);
				}
			}
			throw new IllegalArgumentException();
		}

		private void readEscape(StringBuilder value) {
			if (this.index >= this.input.length()) {
				throw new IllegalArgumentException();
			}
			char escaped = this.input.charAt(this.index++);
			switch (escaped) {
				case '"', '\\', '/' -> value.append(escaped);
				case 'b' -> value.append('\b');
				case 'f' -> value.append('\f');
				case 'n' -> value.append('\n');
				case 'r' -> value.append('\r');
				case 't' -> value.append('\t');
				case 'u' -> {
					char first = readHexCodeUnit();
					if (Character.isHighSurrogate(first)) {
						expect('\\');
						expect('u');
						char second = readHexCodeUnit();
						if (!Character.isLowSurrogate(second)) {
							throw new IllegalArgumentException();
						}
						value.append(first).append(second);
					}
					else if (Character.isLowSurrogate(first)) {
						throw new IllegalArgumentException();
					}
					else {
						value.append(first);
					}
				}
				default -> throw new IllegalArgumentException();
			}
		}

		private char readHexCodeUnit() {
			int value = 0;
			for (int count = 0; count < 4; count++) {
				if (this.index >= this.input.length()) {
					throw new IllegalArgumentException();
				}
				int digit = Character.digit(this.input.charAt(this.index++), 16);
				if (digit < 0) {
					throw new IllegalArgumentException();
				}
				value = value * 16 + digit;
			}
			return (char) value;
		}

		int readInt() {
			long value = readLong();
			if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
				throw new IllegalArgumentException();
			}
			return (int) value;
		}

		long readLong() {
			int start = this.index;
			if (peek('-')) {
				this.index++;
			}
			if (this.index >= this.input.length()) {
				throw new IllegalArgumentException();
			}
			if (this.input.charAt(this.index) == '0') {
				this.index++;
			}
			else if (this.input.charAt(this.index) >= '1'
					&& this.input.charAt(this.index) <= '9') {
				while (this.index < this.input.length()
						&& Character.isDigit(this.input.charAt(this.index))) {
					this.index++;
				}
			}
			else {
				throw new IllegalArgumentException();
			}
			try {
				return Long.parseLong(this.input.substring(start, this.index));
			}
			catch (NumberFormatException exception) {
				throw new IllegalArgumentException();
			}
		}

		boolean consume(char expected) {
			if (peek(expected)) {
				this.index++;
				return true;
			}
			return false;
		}

		boolean peek(char expected) {
			return this.index < this.input.length()
					&& this.input.charAt(this.index) == expected;
		}

		void expect(char expected) {
			if (!consume(expected)) {
				throw new IllegalArgumentException();
			}
		}

		void requireEnd() {
			if (this.index != this.input.length()) {
				throw new IllegalArgumentException();
			}
		}
	}
}
