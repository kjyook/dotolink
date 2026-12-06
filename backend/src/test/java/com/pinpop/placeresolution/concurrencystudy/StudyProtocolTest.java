package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashSet;

import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Route;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class StudyProtocolTest {

	@Test
	void fixesCandidateRolesCountsAndAlternativeNamespace() {
		var candidates = StudyProtocol.candidates();

		assertThat(candidates).hasSize(445);
		assertThat(candidates.getFirst().id()).isEqualTo("current-global-fail-fast");
		assertThat(candidates.getFirst().comparison()).isFalse();
		assertThat(candidates.stream().filter(StudyProtocol.Candidate::comparison)).hasSize(444);
		assertThat(candidates).noneMatch(candidate -> candidate.id().startsWith("alt-"));
	}

	@Test
	void steadyOffersAreFixedAndCandidateIndependent() {
		var preview = StudyProtocol.steadyTrace(Route.PREVIEW, 0);
		var place = StudyProtocol.steadyTrace(Route.PLACE_RESOLUTION_ONE, 29);

		assertThat(preview).hasSize(32);
		assertThat(preview).extracting(StudyProtocol.RequestTrace::offerAtMillis)
				.containsExactlyElementsOf(java.util.stream.LongStream.range(0, 32)
						.map(index -> index * 90_000).boxed().toList());
		assertThat(place).extracting(StudyProtocol.RequestTrace::offerAtMillis)
				.containsExactlyElementsOf(java.util.stream.LongStream.range(0, 32)
						.map(index -> index * 95_000).boxed().toList());
		assertThat(StudyProtocol.observationWindowMillis("steady-single", preview))
				.isEqualTo(2_880_000);
		assertThat(StudyProtocol.observationWindowMillis("steady-single", place))
				.isEqualTo(3_065_000);
	}

	@Test
	void steadyDigestUsesTheTwoActualRouteSubrunsWithoutOrdinalOffset() {
		var preview = StudyProtocol.steadyTrace(Route.PREVIEW, 0);
		var place = StudyProtocol.steadyTrace(Route.PLACE_RESOLUTION_ONE, 0);
		assertThat(StudyProtocol.steadyTraceDigest(
				StudyProtocol.PROFILES.getFirst(), 0, preview, place))
				.isEqualTo(StudyProtocol.traceDigest(
						"steady-single", StudyProtocol.PROFILES.getFirst(), 0));

		var offset = place.stream()
				.map(request -> request.withTraceOrdinal(request.traceOrdinal() + 32))
				.toList();
		assertThatThrownBy(() -> StudyProtocol.steadyTraceDigest(
				StudyProtocol.PROFILES.getFirst(), 0, preview, offset))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("subrun ordinal");
	}

	@Test
	void blockShufflePreservesEveryTenThenOnePairForAllSeeds() {
		for (int seed : StudyProtocol.SEEDS) {
			var trace = StudyProtocol.trace("kakao-skew", seed);
			HashSet<String> blocks = new HashSet<>();
			assertThat(trace).hasSize(32);
			for (int index = 0; index < trace.size(); index += 2) {
				var ten = trace.get(index);
				var one = trace.get(index + 1);
				assertThat(ten.route()).isEqualTo(Route.PLACE_RESOLUTION_TEN);
				assertThat(one.route()).isEqualTo(Route.PLACE_RESOLUTION_ONE);
				assertThat(ten.blockId()).isEqualTo(one.blockId());
				assertThat(blocks.add(ten.blockId())).isTrue();
				assertThat(ten.traceOrdinal()).isEqualTo(index);
				assertThat(one.traceOrdinal()).isEqualTo(index + 1);
			}
			assertThat(blocks).hasSize(16);
		}
	}

	@Test
	void cancellationMatrixShufflesTheExactStateTriggerPairsWithoutIdentityDrift() {
		var seedZero = StudyProtocol.trace("cancel-deadline", 0);
		var seedOne = StudyProtocol.trace("cancel-deadline", 1);
		assertThat(seedZero).hasSize(36);
		assertThat(seedOne).hasSize(36);
		assertThat(seedZero).extracting(StudyProtocol.RequestTrace::id)
				.containsExactlyInAnyOrderElementsOf(
						seedOne.stream().map(StudyProtocol.RequestTrace::id).toList());
		assertThat(seedZero).extracting(StudyProtocol.RequestTrace::id)
				.isNotEqualTo(seedOne.stream().map(StudyProtocol.RequestTrace::id).toList());
		StudyProtocol.validateCancelDeadlineTrace(seedZero);
		StudyProtocol.validateCancelDeadlineTrace(seedOne);

		var drift = new ArrayList<>(seedZero);
		drift.set(0, new StudyProtocol.RequestTrace(
				"wrong", drift.get(0).traceOrdinal(), Route.PLACE_RESOLUTION_ONE,
				0, StudyProtocol.Outcome.CANCELLED,
				"UNKNOWN|EXPLICIT_CANCEL", "TARGET"));
		assertThatThrownBy(() -> StudyProtocol.validateCancelDeadlineTrace(drift))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("case identity");
	}

	@Test
	void reversedMemberDuplicateBlockAndOrdinalDriftFailClosed() {
		var canonical = StudyProtocol.trace("kakao-skew", 0);
		var reversed = new ArrayList<>(canonical);
		reversed.set(0, canonical.get(1));
		reversed.set(1, canonical.get(0));
		assertThatThrownBy(() -> StudyProtocol.validateBlockShuffle(reversed))
				.isInstanceOf(IllegalStateException.class);

		var duplicated = new ArrayList<>(canonical);
		duplicated.set(2, canonical.get(0).withTraceOrdinal(2));
		duplicated.set(3, canonical.get(1).withTraceOrdinal(3));
		assertThatThrownBy(() -> StudyProtocol.validateBlockShuffle(duplicated))
				.isInstanceOf(IllegalStateException.class);

		var ordinalDrift = new ArrayList<>(canonical);
		ordinalDrift.set(0, canonical.get(0).withTraceOrdinal(31));
		assertThatThrownBy(() -> StudyProtocol.validateBlockShuffle(ordinalDrift))
				.isInstanceOf(IllegalStateException.class);

		var blockSubstitution = new ArrayList<>(canonical);
		var first = blockSubstitution.get(0);
		var second = blockSubstitution.get(1);
		blockSubstitution.set(0, new StudyProtocol.RequestTrace(
				first.id(), first.traceOrdinal(), first.route(), 0,
				first.outcome(), "foreign", first.memberId()));
		blockSubstitution.set(1, new StudyProtocol.RequestTrace(
				second.id(), second.traceOrdinal(), second.route(), 0,
				second.outcome(), "foreign", second.memberId()));
		assertThatThrownBy(() -> StudyProtocol.validateBlockShuffle(blockSubstitution))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("block set");

		var timingDrift = new ArrayList<>(canonical);
		var timing = timingDrift.get(0);
		timingDrift.set(0, new StudyProtocol.RequestTrace(
				timing.id(), timing.traceOrdinal(), timing.route(), 1,
				timing.outcome(), timing.blockId(), timing.memberId()));
		assertThatThrownBy(() -> StudyProtocol.validateBlockShuffle(timingDrift))
				.isInstanceOf(IllegalStateException.class);

		var outcomeDrift = new ArrayList<>(canonical);
		var outcome = outcomeDrift.get(0);
		outcomeDrift.set(0, new StudyProtocol.RequestTrace(
				outcome.id(), outcome.traceOrdinal(), outcome.route(), 0,
				StudyProtocol.Outcome.PARTIAL, outcome.blockId(), outcome.memberId()));
		assertThatThrownBy(() -> StudyProtocol.validateBlockShuffle(outcomeDrift))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void metricReducerDescriptorNameAndUnknownFieldDriftFailClosed() {
		ObjectNode reducerDrift = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) reducerDrift.path("measurement").path("metricSemantics").get(11))
				.put("reducer", "NEAREST_RANK_P95");
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(reducerDrift))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("metric contract drift");

		ObjectNode descriptorDrift = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		ObjectNode descriptor = (ObjectNode) descriptorDrift.path("scenarios").get(1)
				.path("observationDescriptor");
		descriptor.remove("firstScheduledOfferMillis");
		descriptor.put("firstOfferMillis", 0);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(descriptorDrift))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("observation descriptor drift");

		ObjectNode extraField = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) extraField.path("measurement").path("metricSemantics").get(0))
				.put("unknown", true);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(extraField))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("metric contract drift");
	}

	@Test
	void burstFailureAndTimeoutOutcomePathDriftFailsClosed() {
		ObjectNode drift = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		ObjectNode failurePath = (ObjectNode) drift.path("scenarios").get(1)
				.path("outcomePaths").get(1);
		failurePath.withArray("stageSequence").add("GEMINI");

		assertThatThrownBy(() -> StudyProtocol.validateProtocol(drift))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("outcome path drift");
	}

	@Test
	void gridTimingDeadlineSeedAndSameTimeExecutionDriftFailClosed() {
		ObjectNode grid = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		var globalN = (tools.jackson.databind.node.ArrayNode) grid.path("candidateGrid")
				.path("global").path("n");
		globalN.remove(0);
		globalN.insert(0, 3);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(grid))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("candidate grid");

		ObjectNode timing = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) timing.path("timingProfiles").get(0)).put("apifyMillis", 1);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(timing))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("timing profile");

		ObjectNode deadline = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) deadline.path("routeDeadlinesMillis")).put("PREVIEW", 1);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(deadline))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("deadline/seed/same-time");

		ObjectNode seed = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) seed.path("seeds")).put("last", 28);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(seed))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("deadline/seed/same-time");

		ObjectNode sameTime = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) sameTime.path("sameTimeRules")).put("cleanupBeforeRelease", false);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(sameTime))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("deadline/seed/same-time");

		ObjectNode applicability = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) applicability.path("scenarios").get(1))
				.put("fairnessApplicable", false);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(applicability))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("scenario order/applicability");

		ObjectNode reducer = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) reducer.path("scenarios").get(0).path("routeReducer"))
				.put("bounds", "SUM");
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(reducer))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("steady route reducer");

		ObjectNode blockShuffle = (ObjectNode) StudyProtocol.protocolNode().deepCopy();
		((ObjectNode) blockShuffle.path("scenarios").get(2))
				.put("preserveMemberOrder", false);
		assertThatThrownBy(() -> StudyProtocol.validateProtocol(blockShuffle))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("shuffle contract");
	}
}
