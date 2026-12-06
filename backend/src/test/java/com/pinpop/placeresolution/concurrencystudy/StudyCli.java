package com.pinpop.placeresolution.concurrencystudy;

import java.nio.file.Path;
import java.util.List;

/** Gradle-owned generation and read-only verification entrypoint. */
public final class StudyCli {

	private StudyCli() {
	}

	public static void main(String[] args) {
		if (args.length != 2 || !("generate".equals(args[0]) || "verify".equals(args[0]))) {
			throw new IllegalArgumentException("usage: StudyCli <generate|verify> <repository-root>");
		}
		StudyArtifacts artifacts = new StudyArtifacts(Path.of(args[1]));
		StudyArtifacts.Generated result = "generate".equals(args[0])
				? artifacts.generate() : artifacts.verifyReadOnly();
		List<Long> wall = result.replay().measuredWallNanos().stream().sorted().toList();
		long p50 = percentile(wall, 50);
		long p95 = percentile(wall, 95);
		System.out.println("PP-154 study " + args[0] + " PASS");
		System.out.println("outcome=" + result.outcome()
				+ " selectedCandidateId=" + result.selectedCandidateId());
		System.out.println("replayWallP50Micros=" + p50 / 1_000
				+ " replayWallP95Micros=" + p95 / 1_000);
		System.out.println("observedJavaFeature=" + Runtime.version().feature()
				+ " observedOsFamily=" + osFamily()
				+ " observedProcessorCount=" + Runtime.getRuntime().availableProcessors());
	}

	private static long percentile(List<Long> values, int percentile) {
		if (values.isEmpty()) {
			return 0;
		}
		int rank = (int) Math.ceil((percentile / 100d) * values.size());
		return values.get(Math.max(0, rank - 1));
	}

	private static String osFamily() {
		String name = System.getProperty("os.name", "unknown").toLowerCase(java.util.Locale.ROOT);
		if (name.contains("mac")) {
			return "MACOS";
		}
		if (name.contains("linux")) {
			return "LINUX";
		}
		if (name.contains("windows")) {
			return "WINDOWS";
		}
		return "OTHER";
	}
}
