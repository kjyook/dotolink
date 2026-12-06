package com.pinpop.placeenrichment.evaluation.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class EvaluationRedactionTest {

	@Test
	void requestLocalIdentitySourceCandidateAndJudgeTextAreAbsentFromPrintableValues() {
		String secret = "do-not-retain-this-raw-value";
		EvaluationContract.Target target = new EvaluationContract.Target(secret,
				"1 Example-ro", null, "Cafe", Instant.parse("2026-09-23T00:00:00Z"));
		EvaluationContract.SourceDocument source = new EvaluationContract.SourceDocument(
				"source-1", URI.create("https://example.test/private?token=hidden"),
				secret, secret, null, 0);
		EvaluationContract.CandidateFact fact = new EvaluationContract.CandidateFact(
				"fact-1", EvaluationContract.Field.FEATURE_REVIEW, secret,
				List.of(new EvaluationContract.EvidenceLocator("source-1", secret)));
		EvaluationContract.ReferenceFact reference = new EvaluationContract.ReferenceFact(
				"ref-1", EvaluationContract.Field.FEATURE_REVIEW, secret, Set.of("source-1"));
		EvaluationContract.CandidateVerdict verdict = new EvaluationContract.CandidateVerdict(
				"candidate-1", "fact-1", "ref-1", EvaluationContract.Verdict.SUPPORTED, secret);

		assertThat(List.of(target, source, fact, reference, verdict))
				.allSatisfy(value -> assertThat(value.toString())
						.doesNotContain(secret, "token=hidden"));
		assertThat(new EvaluationContract.Candidate(EvaluationContract.Arm.B,
				EvaluationContract.CandidateOutcome.SUCCESS, List.of(fact), 1).toString())
				.doesNotContain(secret);
		assertThat(new EvaluationContract.JudgeDecision(List.of(reference), List.of(verdict))
				.toString()).doesNotContain(secret);
	}
}
