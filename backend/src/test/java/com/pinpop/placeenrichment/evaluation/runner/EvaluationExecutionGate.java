package com.pinpop.placeenrichment.evaluation.runner;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.pinpop.placeenrichment.evaluation.core.Search10ArtifactBundle;

/** Provider-call-zero gate for one merged, reviewed, and human-approved attempt. */
final class EvaluationExecutionGate {

	private static final String SPEC_PATH =
			"docs/specs/features/place-enrichment-evaluation-authority-format/spec.md";
	private static final String SUCCESSOR_SPEC_PATH =
			"docs/specs/features/place-enrichment-search-source-fallback/spec.md";
	private static final String LEGACY_SPEC_PATH =
			"docs/specs/features/place-enrichment-search-selection-relaxation/spec.md";
	private static final int GIT_OUTPUT_CAP = 4 * 1_048_576;
	private static final ListHolder SENSITIVE_PATHS = new ListHolder(
			"backend/build.gradle",
			"backend/gradlew",
			"backend/gradle/wrapper",
			"backend/settings.gradle",
			"backend/src/main/java/com/pinpop/modelinference/application/port/out",
			"backend/src/main/java/com/pinpop/modelinference/infrastructure/gemini/GeminiProtocol.java",
			"backend/src/main/java/com/pinpop/modelinference/infrastructure/schema/NetworkntModelOutputSchemaValidator.java",
			"backend/src/test/java/com/pinpop/placeenrichment/evaluation/core",
			"backend/src/test/java/com/pinpop/placeenrichment/evaluation/runner",
			"backend/src/test/resources/place-enrichment/search-llm-evaluation",
			"scripts/run-place-enrichment-search-llm-evaluation.sh",
			"scripts/harness/validate-executions.sh");

	private final Clock clock;
	private final RepositoryInspector repositoryInspector;

	EvaluationExecutionGate(Clock clock, RepositoryInspector repositoryInspector) {
		this.clock = Objects.requireNonNull(clock);
		this.repositoryInspector = Objects.requireNonNull(repositoryInspector);
	}

	static EvaluationExecutionGate production() {
		return new EvaluationExecutionGate(Clock.systemUTC(), new GitRepositoryInspector());
	}

	static java.util.List<String> executionSensitivePaths() {
		return SENSITIVE_PATHS.values();
	}

	ApprovedRun approve(Inputs inputs) {
		Objects.requireNonNull(inputs, "inputs");
		Path repository = directory(inputs.repository(), "repository");
		EvaluationRunProtocol.ParsedRecord record =
				EvaluationRunProtocol.readRecord(repository,
						regularFile(inputs.executionRecord(), "execution record"));
		EvaluationRunProtocol.Authority authority = record.authority();
		EvaluationRunProtocol.Corpus corpus = EvaluationRunProtocol.readCorpus(inputs.corpus());
		require(authority.phase() == corpus.phase(), "record and corpus phase disagree");
		require(authority.caseCount() == corpus.cases().size(),
				"record and corpus case count disagree");
		require(authority.corpusDigest().equals(corpus.digest()),
				"record and corpus digest disagree");
		String artifactDigest = authority.mapFirst()
				? com.pinpop.placeenrichment.evaluation.core.MapFirstArtifactBundle.load().digest()
				: Search10ArtifactBundle.load().digest();
		require(authority.artifactDigest().equals(artifactDigest),
				"record and Search10 artifact digest disagree");

		VerifiedRepository verified = this.repositoryInspector.verify(repository, record,
				authority.reviewedImplementationRef());
		require(authority.runnerSourceDigest().equals(verified.sourceDigest()),
				"record and reviewed runner source digest disagree");
		Path retryPredecessor = retryPredecessorRecord(repository,
				inputs.retryPredecessorRecord(), record);
		EvaluationRunProtocol.RetryPredecessor predecessorReceipt = null;
		if (retryPredecessor != null) {
			predecessorReceipt = this.repositoryInspector.verifyRetryPredecessor(
					repository, retryPredecessor, record);
		}

		Instant now = this.clock.instant();
		require(!authority.pricing().observedAt().isAfter(now)
				&& authority.pricing().validUntil().isAfter(now),
				"approved USD pricing is not current");
		require(authority.terms().allConfirmed(),
				"provider/privacy authority is not fully confirmed");
		require(!authority.evidenceReview().enabled()
				|| authority.terms().chatReviewInputAndRetentionAllowed(),
				"chat review input and account retention are not approved");
		BigDecimal requiredMaximum = authority.requiredMaximumUsd();
		require(authority.attemptBudgetUsd().compareTo(requiredMaximum) >= 0,
				"attempt budget is below the conservative maximum");
		require(authority.availableCreditsUsd().compareTo(requiredMaximum) >= 0,
				"available provider credits are below the conservative maximum");
		require(authority.callCap() >= authority.requiredCallCap(),
				"call cap cannot cover the approved attempt");

		Path reportDirectory = emptyDirectory(repository, inputs.reportDirectory(),
				"report directory", false);
		outsideRepository(repository, corpus.path(), "corpus");
		EvaluationRunProtocol.ResearchBaseline baseline = EvaluationRunProtocol.readBaseline(
				inputs.researchBaseline(), authority.researchBaseline());
		if (baseline == null) {
			require(inputs.researchBaselineProducerRecord() == null,
					"unapproved Research baseline producer record is present");
		}
		else {
			outsideRepository(repository, baseline.path(), "Research baseline");
			Path producer = producerRecord(repository, inputs.researchBaselineProducerRecord(),
					baseline.producerExecutionId());
			this.repositoryInspector.verifyResearchBaselineProducer(repository, producer, baseline);
		}

		Path reviewDirectory = reviewDirectory(repository, inputs.reviewDirectory(), authority);
		PilotBinding pilot = authority.phase() == EvaluationRunProtocol.Phase.FULL
				? verifyPilot(repository, inputs, authority, corpus) : null;

		// Secrets are read only after every non-secret approval and filesystem check succeeds.
		String tavily = credential(inputs.environment(), authority.tavilyCredentialRef());
		String gemini = credential(inputs.environment(), authority.geminiCredentialRef());
		return new ApprovedRun(record, corpus, reportDirectory, reviewDirectory, artifactDigest,
				verified.head(), verified.sourceDigest(), now, tavily, gemini, baseline, pilot,
				predecessorReceipt);
	}

	private static PilotBinding verifyPilot(Path repository, Inputs inputs,
			EvaluationRunProtocol.Authority authority, EvaluationRunProtocol.Corpus fullCorpus) {
		require(inputs.pilotReport() != null && inputs.pilotCorpus() != null
				&& inputs.pilotCleanupReceipt() != null,
				"Full requires Pilot report, corpus, and cleanup receipt inputs");
		Path report = regularFile(inputs.pilotReport(), "Pilot report");
		Path pilotCorpusPath = regularFile(inputs.pilotCorpus(), "Pilot corpus");
		outsideRepository(repository, report, "Pilot report");
		outsideRepository(repository, pilotCorpusPath, "Pilot corpus");
		byte[] reportBytes = bytes(report, "Pilot report", 16 * 1_048_576);
		require(EvaluationRunProtocol.sha256(reportBytes).equals(authority.pilotReportDigest()),
				"Pilot report digest disagrees with approval");
		EvaluationReport.Receipt receipt = EvaluationReport.readReceipt(reportBytes);
		require(receipt.completed() && receipt.phase() == EvaluationRunProtocol.Phase.PILOT,
				"Full requires a completed Pilot report");
		require(receipt.artifactDigest().equals(authority.artifactDigest())
				&& receipt.implementationRef().equals(authority.reviewedImplementationRef()),
				"Pilot and Full reviewed artifacts disagree");
		EvaluationRunProtocol.Corpus pilotCorpus = EvaluationRunProtocol.readCorpus(pilotCorpusPath);
		require(pilotCorpus.phase() == EvaluationRunProtocol.Phase.PILOT
				&& pilotCorpus.digest().equals(receipt.corpusDigest()),
				"Pilot report and Pilot corpus disagree");
		Set<String> overlap = new java.util.HashSet<>(pilotCorpus.providerPlaceIds());
		overlap.retainAll(fullCorpus.providerPlaceIds());
		require(overlap.isEmpty(), "Pilot and Full target sets overlap");
		EvaluationRunProtocol.CleanupReceipt cleanup = EvaluationRunProtocol.readCleanup(
				inputs.pilotCleanupReceipt(), authority.pilotReviewCleanupDigest());
		outsideRepository(repository, inputs.pilotCleanupReceipt(), "Pilot cleanup receipt");
		require(receipt.evidenceReviewEnabled() && receipt.evidenceBundleDigest() != null,
				"Full requires a completed Pilot evidence review");
		requireCompletedHumanReview(cleanup);
		require(cleanup.sealed()
				&& cleanup.pilotExecutionId().equals(receipt.executionId())
				&& cleanup.bundleDigest().equals(receipt.evidenceBundleDigest()),
				"Pilot cleanup receipt belongs to another review bundle");
		return new PilotBinding(receipt.executionId(), receipt.corpusDigest(),
				EvaluationRunProtocol.sha256(reportBytes), cleanup.contentDigest());
	}

	static void requireCompletedHumanReview(EvaluationRunProtocol.CleanupReceipt cleanup) {
		require(cleanup != null && cleanup.reviewComplete(),
				"Full requires a completed Pilot human review");
	}

	private static Path reviewDirectory(Path repository, Path value,
			EvaluationRunProtocol.Authority authority) {
		if (!authority.evidenceReview().enabled()) {
			require(value == null, "raw review directory is not approved");
			return null;
		}
		require(authority.phase() == EvaluationRunProtocol.Phase.PILOT,
				"raw review bundle is Pilot-only");
		Path directory = emptyDirectory(repository, value, "raw review directory", true);
		try {
			Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(directory,
					LinkOption.NOFOLLOW_LINKS);
			require(permissions.stream().allMatch(valuePermission -> valuePermission
					.name().startsWith("OWNER_")),
					"raw review directory must be accessible only to the execution user");
		}
		catch (UnsupportedOperationException ignored) {
			// Non-POSIX platforms are protected by the non-symlink, user-selected directory gate.
		}
		catch (IOException failure) {
			throw new GateFailure("raw review directory permissions cannot be inspected");
		}
		return directory;
	}

	private static Path emptyDirectory(Path repository, Path value, String label,
			boolean review) {
		Path directory = directory(value, label);
		outsideRepository(repository, directory, label);
		try (var entries = Files.list(directory)) {
			require(entries.findAny().isEmpty(), label + " must be empty");
		}
		catch (IOException failure) { throw new GateFailure(label + " cannot be inspected"); }
		return directory;
	}

	private static void outsideRepository(Path repository, Path value, String label) {
		require(pathIsOutside(repository, value, label),
				label + " must stay outside the repository");
	}

	static boolean pathIsOutside(Path repository, Path value, String label) {
		Path repositoryPath = resolvedPath(repository, "repository");
		Path candidate = resolvedPath(value, label);
		return !candidate.startsWith(repositoryPath);
	}

	static Path resolvedPath(Path value, String label) {
		require(value != null, label + " is required");
		Path absolute = value.toAbsolutePath().normalize();
		Path existing = absolute;
		while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
			existing = existing.getParent();
		}
		require(existing != null, label + " has no resolvable ancestor");
		try {
			Path resolved = existing.toRealPath();
			return resolved.resolve(existing.relativize(absolute)).normalize();
		}
		catch (IOException failure) {
			throw new GateFailure(label + " cannot be resolved safely");
		}
	}

	private static Path producerRecord(Path repository, Path value, String executionId) {
		Path producer = regularFile(value, "Research baseline producer record");
		require(producer.startsWith(repository),
				"Research baseline producer record must be inside the repository");
		String relative = repository.relativize(producer).toString().replace('\\', '/');
		require(relative.matches("docs/executions/[a-z0-9]+(?:-[a-z0-9]+)*/"
				+ "[a-z0-9]+(?:-[a-z0-9]+)*\\.md")
				&& relative.endsWith("/" + executionId + ".md"),
				"Research baseline producer record path is invalid");
		return producer;
	}

	private static Path retryPredecessorRecord(Path repository, Path value,
			EvaluationRunProtocol.ParsedRecord retry) {
		if (retry.authority().attemptKind() == EvaluationRunProtocol.AttemptKind.PRIMARY) {
			require(value == null, "primary attempt cannot provide a retry predecessor record");
			return null;
		}
		Path predecessor = regularFile(value, "retry predecessor record");
		require(predecessor.startsWith(repository),
				"retry predecessor record must be inside the repository");
		String relative = repository.relativize(predecessor).toString().replace('\\', '/');
		String featureSlug = EvaluationRunProtocol.featureSlug(retry.relativePath());
		require(relative.matches("docs/executions/" + featureSlug
				+ "/[a-z0-9]+(?:-[a-z0-9]+)*\\.md")
				&& relative.endsWith("/" + retry.authority().predecessorExecutionId() + ".md")
				&& !predecessor.equals(retry.path()),
				"retry predecessor record path is invalid");
		return predecessor;
	}

	private static String credential(Map<String, String> environment, String name) {
		String value = environment.get(name);
		require(value != null && value.matches("[\\x21-\\x7e]+"),
				name + " is unavailable or not transmissible");
		return value;
	}

	private static Path directory(Path value, String label) {
		Path result = resolvedPath(value, label);
		require(Files.isDirectory(result, LinkOption.NOFOLLOW_LINKS)
				&& !Files.isSymbolicLink(result), label + " must be a regular directory");
		return result;
	}

	private static Path regularFile(Path value, String label) {
		Path result = resolvedPath(value, label);
		require(Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS)
				&& !Files.isSymbolicLink(result), label + " must be a regular file");
		return result;
	}

	private static byte[] bytes(Path path, String label, int cap) {
		try {
			byte[] value = Files.readAllBytes(path);
			require(value.length > 0 && value.length <= cap, label + " is outside its byte cap");
			return value;
		}
		catch (IOException failure) { throw new GateFailure(label + " cannot be read"); }
	}

	private static void require(boolean condition, String message) {
		if (!condition) throw new GateFailure(message);
	}

	record Inputs(Path repository, Path executionRecord, Path corpus, Path reportDirectory,
			Path retryPredecessorRecord, Path researchBaseline,
			Path researchBaselineProducerRecord, Path reviewDirectory,
			Path pilotReport, Path pilotCorpus, Path pilotCleanupReceipt,
			Map<String, String> environment) {
		Inputs { environment = Map.copyOf(Objects.requireNonNull(environment)); }
	}

	record ApprovedRun(EvaluationRunProtocol.ParsedRecord record,
			EvaluationRunProtocol.Corpus corpus, Path reportDirectory, Path reviewDirectory,
			String artifactDigest, String implementationRef, String sourceDigest,
			Instant approvedAt, String tavilyCredential, String geminiCredential,
			EvaluationRunProtocol.ResearchBaseline researchBaseline, PilotBinding pilot,
			EvaluationRunProtocol.RetryPredecessor retryPredecessor) {
		ApprovedRun(EvaluationRunProtocol.ParsedRecord record,
				EvaluationRunProtocol.Corpus corpus, Path reportDirectory, Path reviewDirectory,
				String artifactDigest, String implementationRef, String sourceDigest,
				Instant approvedAt, String tavilyCredential, String geminiCredential,
				EvaluationRunProtocol.ResearchBaseline researchBaseline, PilotBinding pilot) {
			this(record, corpus, reportDirectory, reviewDirectory, artifactDigest,
					implementationRef, sourceDigest, approvedAt, tavilyCredential,
					geminiCredential, researchBaseline, pilot, null);
		}
		@Override public String toString() {
			return "ApprovedRun[executionId=" + this.record.executionId() + ", phase="
					+ this.record.authority().phase() + ", credentials=<redacted>]";
		}
	}

	record PilotBinding(String executionId, String corpusDigest, String reportDigest,
			String cleanupDigest) { }
	record VerifiedRepository(String head, String sourceDigest) { }

	@FunctionalInterface
	interface RepositoryInspector {
		VerifiedRepository verify(Path repository, EvaluationRunProtocol.ParsedRecord record,
				String reviewedImplementationRef);

		default void verifyResearchBaselineProducer(Path repository, Path producerRecord,
				EvaluationRunProtocol.ResearchBaseline baseline) {
			EvaluationRunProtocol.verifyBaselineProducerRecord(
					bytes(producerRecord, "Research baseline producer record", 4 * 1_048_576),
					baseline);
		}

		default EvaluationRunProtocol.RetryPredecessor verifyRetryPredecessor(
				Path repository, Path predecessorRecord,
				EvaluationRunProtocol.ParsedRecord retryRecord) {
			return EvaluationRunProtocol.verifyRetryPredecessorRecord(
					bytes(predecessorRecord, "retry predecessor record", 4 * 1_048_576),
					retryRecord);
		}
	}

	static final class GitRepositoryInspector implements RepositoryInspector {
		@Override
		public VerifiedRepository verify(Path repository,
				EvaluationRunProtocol.ParsedRecord record, String reviewedRef) {
			return verifySnapshot(repository, record, reviewedRef, false);
		}

		/** Cleanup is data disposal, not a provider call; a newer runner must not strand old bundles. */
		void verifyCleanup(Path repository, EvaluationRunProtocol.ParsedRecord record) {
			verifySnapshot(repository, record, record.authority().reviewedImplementationRef(), true);
		}

		private VerifiedRepository verifySnapshot(Path repository,
				EvaluationRunProtocol.ParsedRecord record, String reviewedRef,
				boolean cleanup) {
			String head = scalar(git(repository, "rev-parse", "HEAD"));
			String develop = scalar(git(repository, "rev-parse", "refs/remotes/origin/develop"));
			require(head.equals(develop), "runner source is not exact origin/develop");
			require(git(repository, "status", "--porcelain=v1", "--untracked-files=all").length == 0,
					"runner worktree is not clean");
			git(repository, "merge-base", "--is-ancestor", record.specRef(), head);
			git(repository, "merge-base", "--is-ancestor", reviewedRef, head);
			byte[] trackedRecord = git(repository, "show", "HEAD:" + record.relativePath());
			require(Arrays.equals(trackedRecord, bytes(record.path(), "execution record",
					4 * 1_048_576)), "execution record differs from merged bytes");
			String specPath = record.relativePath().startsWith("docs/executions/"
					+ EvaluationRunProtocol.LEGACY_FEATURE_SLUG + "/")
					? LEGACY_SPEC_PATH : record.relativePath().startsWith("docs/executions/"
					+ EvaluationRunProtocol.SUCCESSOR_FEATURE_SLUG + "/")
						? SUCCESSOR_SPEC_PATH : SPEC_PATH;
			if (record.authority().mapFirst()) specPath = "docs/specs/features/"
					+ (record.authority().repair() ? EvaluationRunProtocol.MAP_REPAIR_FEATURE_SLUG
							: EvaluationRunProtocol.MAP_FIRST_FEATURE_SLUG) + "/spec.md";
			if (cleanup) {
				for (String feature : java.util.List.of(EvaluationRunProtocol.PARKING_REPAIR_FEATURE_SLUG,
						EvaluationRunProtocol.PREVIOUS_SUCCESSOR_FEATURE_SLUG,
						EvaluationRunProtocol.OLDER_SUCCESSOR_FEATURE_SLUG))
					if (record.relativePath().startsWith("docs/executions/" + feature + "/"))
						specPath = "docs/specs/features/" + feature + "/spec.md";
			}
			String spec = new String(git(repository, "show", record.specRef() + ":" + specPath),
					StandardCharsets.UTF_8);
			require("Reviewed".equals(metadata(spec, "Status")),
					"execution spec snapshot is not Reviewed");
			require(reviewedRef.equals(metadata(spec, "Implementation ref")),
					"execution implementation ref disagrees with Reviewed spec");
			String currentDigest = treeDigest(repository, head);
			if (!cleanup) {
				require(currentDigest.equals(treeDigest(repository, reviewedRef)),
						"execution-sensitive source differs from the Reviewed implementation");
			}
			return new VerifiedRepository(head, currentDigest);
		}

		@Override
		public void verifyResearchBaselineProducer(Path repository, Path producerRecord,
				EvaluationRunProtocol.ResearchBaseline baseline) {
			String relative = repository.relativize(producerRecord).toString().replace('\\', '/');
			byte[] merged = git(repository, "show", "HEAD:" + relative);
			require(Arrays.equals(merged, bytes(producerRecord,
					"Research baseline producer record", 4 * 1_048_576)),
					"Research baseline producer record differs from merged bytes");
			EvaluationRunProtocol.BaselineProducerRecord producer =
					EvaluationRunProtocol.verifyBaselineProducerRecord(merged, baseline);
			git(repository, "merge-base", "--is-ancestor", producer.approvalCommit(), "HEAD");
			byte[] approved = git(repository, "show", producer.approvalCommit() + ":" + relative);
			EvaluationRunProtocol.verifyBaselineProducerApproval(approved, baseline);
		}

		@Override
		public EvaluationRunProtocol.RetryPredecessor verifyRetryPredecessor(
				Path repository, Path predecessorRecord,
				EvaluationRunProtocol.ParsedRecord retryRecord) {
			String relative = repository.relativize(predecessorRecord).toString().replace('\\', '/');
			byte[] merged = git(repository, "show", "HEAD:" + relative);
			require(Arrays.equals(merged, bytes(predecessorRecord,
					"retry predecessor record", 4 * 1_048_576)),
					"retry predecessor record differs from merged bytes");
			EvaluationRunProtocol.RetryPredecessor predecessor =
					EvaluationRunProtocol.verifyRetryPredecessorRecord(merged, retryRecord);
			git(repository, "merge-base", "--is-ancestor", predecessor.approvalCommit(), "HEAD");
			byte[] approved = git(repository, "show",
					predecessor.approvalCommit() + ":" + relative);
			EvaluationRunProtocol.verifyRetryPredecessorApproval(approved,
					predecessor.executionId());
			return predecessor;
		}

		static String treeDigest(Path repository, String ref) {
			java.util.List<String> arguments = new java.util.ArrayList<>(
					java.util.List.of("ls-tree", "-r", "--full-tree", ref, "--"));
			arguments.addAll(SENSITIVE_PATHS.values());
			byte[] manifest = git(repository, arguments.toArray(String[]::new));
			require(manifest.length > 0, "execution-sensitive source manifest is empty");
			return EvaluationRunProtocol.sha256(manifest);
		}

		private static byte[] git(Path repository, String... arguments) {
			try {
				java.util.List<String> command = new java.util.ArrayList<>();
				command.add(Files.isExecutable(Path.of("/usr/bin/git")) ? "/usr/bin/git" : "git");
				command.add("-C");
				command.add(repository.toString());
				command.add("--no-optional-locks");
				command.add("-c");
				command.add("core.fsmonitor=false");
				command.add("-c");
				command.add("core.hooksPath=/dev/null");
				command.addAll(java.util.List.of(arguments));
				ProcessBuilder builder = new ProcessBuilder(command)
						.redirectError(ProcessBuilder.Redirect.DISCARD);
				Map<String, String> environment = builder.environment();
				environment.keySet().removeIf(key -> key.startsWith("GIT_")
						|| key.toLowerCase(java.util.Locale.ROOT).endsWith("_proxy"));
				environment.put("GIT_CONFIG_NOSYSTEM", "1");
				environment.put("LC_ALL", "C");
				Process process = builder.start();
				byte[] output = bounded(process, GIT_OUTPUT_CAP);
				int exit = process.waitFor();
				require(exit == 0, "trusted Git binding failed");
				return output;
			}
			catch (IOException failure) { throw new GateFailure("trusted Git binding failed"); }
			catch (InterruptedException failure) {
				Thread.currentThread().interrupt();
				throw new GateFailure("trusted Git binding interrupted");
			}
		}

		private static byte[] bounded(Process process, int cap) throws IOException {
			try (var input = process.getInputStream(); var output = new ByteArrayOutputStream()) {
				byte[] buffer = new byte[8_192];
				int read;
				while ((read = input.read(buffer)) >= 0) {
					if ((long) output.size() + read > cap) {
						process.destroyForcibly();
						throw new GateFailure("trusted Git output exceeded its cap");
					}
					output.write(buffer, 0, read);
				}
				return output.toByteArray();
			}
		}

		private static String scalar(byte[] value) {
			String result = new String(value, StandardCharsets.UTF_8).strip();
			require(!result.isEmpty() && result.indexOf('\n') < 0,
					"trusted Git scalar output is invalid");
			return result;
		}

		private static String metadata(String value, String key) {
			String prefix = key + ": ";
			String found = null;
			for (String line : value.split("\\n", -1)) {
				if (line.startsWith(prefix)) {
					require(found == null, "Reviewed spec metadata is duplicated");
					found = line.substring(prefix.length());
				}
			}
			require(found != null && !found.isBlank(), "Reviewed spec metadata is missing");
			return found;
		}
	}

	private record ListHolder(java.util.List<String> values) {
		ListHolder(String... values) { this(java.util.List.of(values)); }
	}

	static final class GateFailure extends RuntimeException {
		GateFailure(String message) { super(message, null, false, false); }
	}
}
