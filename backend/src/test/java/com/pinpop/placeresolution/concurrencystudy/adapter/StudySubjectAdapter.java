package com.pinpop.placeresolution.concurrencystudy.adapter;

/** Test-only PP-154/PP-155 implementation-under-test boundary. */
public interface StudySubjectAdapter {

	String contractVersion();

	String subjectId();

	StudyRole role();

	StudyConfiguration configuration();

	StudyHandoffIdentity handoffIdentity();

	StudySnapshot execute();
}
