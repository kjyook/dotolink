package com.pinpop.extraction.architecture;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.domain.JavaClasses;

class ExtractionArchitectureTest {

	private static final String EXTRACTION_PACKAGE = "com.pinpop.extraction";

	private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(EXTRACTION_PACKAGE);

	@Test
	void productionExtractionGraphSatisfiesEveryFailClosedRule() {
		ExtractionArchitectureRules.all(EXTRACTION_PACKAGE)
				.forEach(rule -> rule.check(PRODUCTION_CLASSES));
	}
}
