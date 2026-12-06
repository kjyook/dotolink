package com.pinpop.placeresolution.concurrencystudy.adapter;

import java.util.Objects;
import java.util.function.Supplier;

public final class FunctionalStudySubjectAdapter implements StudySubjectAdapter {

	private final String version;
	private final String id;
	private final StudyRole role;
	private final StudyConfiguration configuration;
	private final StudyHandoffIdentity handoffIdentity;
	private final Supplier<StudySnapshot> execution;

	public FunctionalStudySubjectAdapter(
			String version,
			String id,
			StudyRole role,
			StudyConfiguration configuration,
			StudyHandoffIdentity handoffIdentity,
			Supplier<StudySnapshot> execution) {
		this.version = Objects.requireNonNull(version, "version");
		this.id = Objects.requireNonNull(id, "id");
		this.role = Objects.requireNonNull(role, "role");
		this.configuration = Objects.requireNonNull(configuration, "configuration");
		this.handoffIdentity = Objects.requireNonNull(handoffIdentity, "handoffIdentity");
		this.execution = Objects.requireNonNull(execution, "execution");
	}

	@Override
	public String contractVersion() {
		return this.version;
	}

	@Override
	public String subjectId() {
		return this.id;
	}

	@Override
	public StudyRole role() {
		return this.role;
	}

	@Override
	public StudyConfiguration configuration() {
		return this.configuration;
	}

	@Override
	public StudyHandoffIdentity handoffIdentity() {
		return this.handoffIdentity;
	}

	@Override
	public StudySnapshot execute() {
		return this.execution.get();
	}
}
