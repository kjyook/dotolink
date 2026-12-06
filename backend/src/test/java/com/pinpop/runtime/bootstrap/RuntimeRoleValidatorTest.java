package com.pinpop.runtime.bootstrap;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class RuntimeRoleValidatorTest {

	@ParameterizedTest
	@MethodSource("allowedProfileSelections")
	void allowsNoProfileOrExactlyOneExplicitRuntimeRole(String[] activeProfiles, String[] defaultProfiles) {
		assertThatCode(() -> RuntimeRoleValidator.validate(activeProfiles, defaultProfiles)).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@MethodSource("rejectedProfileSelections")
	void rejectsExplicitSelectionsWithoutExactlyOneRuntimeRole(String[] activeProfiles, String[] defaultProfiles) {
		assertThatThrownBy(() -> RuntimeRoleValidator.validate(activeProfiles, defaultProfiles))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage(RuntimeRoleValidator.INVALID_SELECTION_MESSAGE);
	}

	@Test
	void failureDoesNotEchoProfilesOrConfigurationValues() {
		assertThatThrownBy(() -> RuntimeRoleValidator.validate(
				new String[] {"api", "worker", "credential-do-not-log"},
				new String[] {"default"}))
				.hasMessage(RuntimeRoleValidator.INVALID_SELECTION_MESSAGE)
				.hasMessageNotContaining("api")
				.hasMessageNotContaining("worker")
				.hasMessageNotContaining("credential-do-not-log");
	}

	private static Stream<Arguments> allowedProfileSelections() {
		return Stream.of(
				Arguments.of(new String[] {}, new String[] {"default"}),
				Arguments.of(new String[] {}, new String[] {}),
				Arguments.of(new String[] {"api"}, new String[] {"default"}),
				Arguments.of(new String[] {"worker"}, new String[] {"default"}),
				Arguments.of(new String[] {"api", "local-compose"}, new String[] {"default"}),
				Arguments.of(new String[] {"worker", "local-compose"}, new String[] {"default"}),
				Arguments.of(new String[] {"test", "api", "local-compose"}, new String[] {"default"}),
				Arguments.of(new String[] {"test", "worker", "local-compose"}, new String[] {"default"}),
				Arguments.of(new String[] {}, new String[] {"api"}),
				Arguments.of(new String[] {}, new String[] {"worker", "local-compose"}),
				Arguments.of(new String[] {"api"}, new String[] {"api", "worker"}));
	}

	private static Stream<Arguments> rejectedProfileSelections() {
		return Stream.of(
				Arguments.of(new String[] {"api", "worker"}, new String[] {"default"}),
				Arguments.of(new String[] {"api", "worker", "local-compose"}, new String[] {"default"}),
				Arguments.of(new String[] {"local-compose"}, new String[] {"default"}),
				Arguments.of(new String[] {"test"}, new String[] {"default"}),
				Arguments.of(new String[] {"test", "local-compose"}, new String[] {"default"}),
				Arguments.of(new String[] {}, new String[] {"api", "worker"}),
				Arguments.of(new String[] {}, new String[] {"local-compose"}),
				Arguments.of(new String[] {}, new String[] {"default", "test"}));
	}
}
