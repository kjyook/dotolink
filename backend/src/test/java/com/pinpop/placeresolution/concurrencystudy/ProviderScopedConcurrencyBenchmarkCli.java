package com.pinpop.placeresolution.concurrencystudy;

import java.nio.file.Path;

/** Dedicated default-off entrypoint; standard test/check tasks never invoke it. */
public final class ProviderScopedConcurrencyBenchmarkCli {

	private ProviderScopedConcurrencyBenchmarkCli() {
	}

	public static void main(String[] args) {
		if (args.length != 2) {
			throw new IllegalArgumentException("expected generate|verify and repository root");
		}
		ProviderScopedConcurrencyBenchmark benchmark =
				new ProviderScopedConcurrencyBenchmark(Path.of(args[1]));
		switch (args[0]) {
			case "generate" -> benchmark.generate();
			case "verify" -> benchmark.verify();
			default -> throw new IllegalArgumentException("unknown benchmark command");
		}
	}
}
