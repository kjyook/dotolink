package com.pinpop.extraction.application.port.in;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** Filesystem access to the canonical contract fixtures shared with the TypeScript suite. */
final class ContractFixtures {

	static final Path FIXTURE_DIR = Path.of("src", "test", "resources", "url-preview", "contract");
	static final Path INVALID_DIR = FIXTURE_DIR.resolve("invalid");

	private ContractFixtures() {
	}

	static String read(Path file) {
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		}
		catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
	}

	static List<Path> validResponseFixtures() {
		return listJson(FIXTURE_DIR).stream()
				.filter(path -> path.getFileName().toString().startsWith("preview-response-"))
				.toList();
	}

	static List<Path> problemFixtures() {
		return listJson(FIXTURE_DIR).stream()
				.filter(path -> path.getFileName().toString().startsWith("problem-"))
				.toList();
	}

	static List<Path> invalidFixtures() {
		return listJson(INVALID_DIR);
	}

	private static List<Path> listJson(Path directory) {
		try (Stream<Path> entries = Files.list(directory)) {
			return entries
					.filter(path -> path.getFileName().toString().endsWith(".json"))
					.sorted()
					.toList();
		}
		catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
	}
}
