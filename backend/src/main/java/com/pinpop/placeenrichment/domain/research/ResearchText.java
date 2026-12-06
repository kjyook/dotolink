package com.pinpop.placeenrichment.domain.research;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/** Shared deterministic normalization and bounded Markdown line scanning. */
public final class ResearchText {

	private static final int MAX_LINES = 4_096;

	private ResearchText() {
	}

	public static Document document(String raw) {
		LogicalDocument logical = logicalDocument(raw);
		List<Line> lines = new ArrayList<>();
		boolean rejected = false;
		for (LogicalLine line : logical.lines()) {
			if (line.blank()) {
				continue;
			}
			if (line.oversize()) {
				rejected = true;
				continue;
			}
			lines.add(new Line(line.ordinal(), line.value()));
		}
		return new Document(List.copyOf(lines), rejected, logical.truncatedLines());
	}

	public static LogicalDocument logicalDocument(String raw) {
		if (raw == null) {
			return new LogicalDocument(List.of(), false);
		}
		String normalized = Normalizer.normalize(
				raw.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC);
		String[] source = normalized.split("\n", -1);
		List<LogicalLine> lines = new ArrayList<>();
		int length = Math.min(source.length, MAX_LINES);
		for (int index = 0; index < length; index++) {
			String normalizedLine = horizontalSpace(source[index]);
			boolean blank = normalizedLine.isBlank();
			boolean oversize = !blank
					&& normalizedLine.getBytes(StandardCharsets.UTF_8).length > 1_024;
			lines.add(new LogicalLine(index, normalizedLine.stripTrailing(), blank, oversize));
		}
		return new LogicalDocument(List.copyOf(lines), source.length > MAX_LINES);
	}

	public static String sourceTitle(String value) {
		if (value == null) {
			return null;
		}
		if (value.indexOf('\u2028') >= 0 || value.indexOf('\u2029') >= 0) {
			return null;
		}
		String normalized = Normalizer.normalize(
				value.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' '),
				Normalizer.Form.NFC);
		StringBuilder output = new StringBuilder();
		boolean space = false;
		for (int index = 0; index < normalized.length();) {
			int codePoint = normalized.codePointAt(index);
			if (unicodeWhiteSpace(codePoint)) {
				space = !output.isEmpty();
			}
			else {
				if (space) {
					output.append(' ');
					space = false;
				}
				output.appendCodePoint(codePoint);
			}
			index += Character.charCount(codePoint);
		}
		String result = output.toString();
		if (result.isEmpty() || result.getBytes(StandardCharsets.UTF_8).length > 256
				|| result.codePoints().anyMatch(codePoint -> {
					int type = Character.getType(codePoint);
					return type == Character.CONTROL || type == Character.FORMAT
							|| codePoint == 0x2028 || codePoint == 0x2029;
				})) {
			return null;
		}
		return result;
	}

	private static boolean unicodeWhiteSpace(int codePoint) {
		return codePoint >= 0x09 && codePoint <= 0x0d
				|| codePoint == 0x20 || codePoint == 0x85 || codePoint == 0xa0
				|| codePoint == 0x1680 || codePoint >= 0x2000 && codePoint <= 0x200a
				|| codePoint == 0x2028 || codePoint == 0x2029 || codePoint == 0x202f
				|| codePoint == 0x205f || codePoint == 0x3000;
	}

	static String horizontalSpace(String value) {
		StringBuilder output = new StringBuilder();
		for (int index = 0; index < value.length();) {
			int codePoint = value.codePointAt(index);
			boolean horizontal = codePoint == '\t'
					|| Character.getType(codePoint) == Character.SPACE_SEPARATOR;
			if (horizontal) {
				output.append(' ');
			}
			else {
				output.appendCodePoint(codePoint);
			}
			index += Character.charCount(codePoint);
		}
		return output.toString();
	}

	public record Document(List<Line> lines, boolean rejectedLine, boolean truncatedLines) {
	}

	public record LogicalDocument(List<LogicalLine> lines, boolean truncatedLines) {
	}

	public record LogicalLine(int ordinal, String value, boolean blank, boolean oversize) {

		public boolean eligible() {
			return !this.blank && !this.oversize;
		}
	}

	public record Line(int ordinal, String value) {
	}
}
