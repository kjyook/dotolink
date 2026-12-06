package com.pinpop.extraction.architecture.fixtures.registrationimport.application.service;

import org.springframework.context.annotation.Import;

@Import(DirectImportRegistration.ImportedType.class)
public final class DirectImportRegistration {

	static final class ImportedType {
	}
}
